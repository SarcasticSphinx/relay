"""Makes Keyless's English model from NVIDIA's Parakeet TDT: english.py <folder of the unpacked .nemo file> <new file> [pair|dot]

The large weights become 4 bits each, in groups of 32 with a scale of their own. With `pair` or `dot` they are laid out as those kernels of the engine want
them, so that the file can be used as it is, without reading it first: `pair` is for processors with i8mm and for Intel's, `dot` for Apple's. Needs numpy.
"""
import collections
import glob
import pickle
import re
import struct
import sys
import zipfile

import numpy as np

GROUP = 32
CHANNELS = 256
TYPES = {"FloatStorage": np.float32, "HalfStorage": np.float16, "LongStorage": np.int64, "IntStorage": np.int32, "DoubleStorage": np.float64,
         "BoolStorage": np.bool_, "ByteStorage": np.uint8, "BFloat16Storage": np.uint16}


def weights(path):
    """The weights of a PyTorch file, without PyTorch. Only plain tensors are let through, so nothing in the file is ever run."""
    z = zipfile.ZipFile(path)
    root = [n for n in z.namelist() if n.endswith("data.pkl")][0][:-8]

    def tensor(storage, offset, size, stride, *_):
        kind, key = storage
        a = np.frombuffer(z.read(root + "data/" + key), dtype=kind)
        want, s = [], 1
        for d in reversed(size):
            want.insert(0, s)
            s *= d
        if tuple(stride) == tuple(want):
            return a[offset:offset + s].reshape(size)
        return np.lib.stride_tricks.as_strided(a[offset:], size, [x * a.itemsize for x in stride]).copy()

    class Plain(pickle.Unpickler):
        def find_class(self, module, name):
            if (module, name) == ("collections", "OrderedDict"):
                return collections.OrderedDict
            if (module, name) == ("torch._utils", "_rebuild_tensor_v2"):
                return tensor
            if (module, name) == ("torch._utils", "_rebuild_parameter"):
                return lambda d, *_: d
            if module == "torch" and name in TYPES:
                return TYPES[name]
            raise pickle.UnpicklingError(f"more than tensors: {module}.{name}")

        def persistent_load(self, p):
            return p[1], p[2]

    return Plain(z.open(root + "data.pkl")).load()


def model(folder):
    """The settings, and each tensor with its name and how it is kept: None as it is, 4 or 8 for that many bits with a scale for each group or row."""
    d = weights(glob.glob(folder + "/*model_weights.ckpt")[0])
    get = lambda k: np.asarray(d[k], dtype=np.float32)
    layers = 1 + max(int(re.match(r"encoder\.layers\.(\d+)\.", k).group(1)) for k in d if k.startswith("encoder.layers."))
    bias = "encoder.layers.0.feed_forward1.linear1.bias" in d
    size = get("encoder.pre_encode.out.weight").shape[0]
    deep = sum(k.startswith("decoder.prediction.dec_rnn.lstm.weight_ih_l") for k in d)
    settings = dict(bins=get("preprocessor.featurizer.fb").shape[1], d=size, layers=layers, heads=get("encoder.layers.0.self_attn.pos_bias_u").shape[0],
                    hidden=get("decoder.prediction.embed.weight").shape[1], deep=deep, bias=int(bias))
    pieces = [l.split("\t")[0] for l in open(glob.glob(folder + "/*tokenizer.vocab")[0], encoding="utf-8").read().split("\n") if l]
    all = []

    def put(name, a, bits=None, group=GROUP):
        all.append((name, np.ascontiguousarray(a, dtype=np.float32), bits and (bits, group)))

    def row(name, a):  # one scale for a row, where the sound is kept in 16 bits
        put(name, a, 8, a.shape[1])

    def linear(name, of, bias=True, by=lambda n, a: put(n, a, 4)):
        a = get(of + ".weight")
        by(name + ".weight", a.reshape(a.shape[0], -1))
        if bias:
            put(name + ".bias", get(of + ".bias"))

    def norm(name, of):
        put(name + ".norm.weight", get(of + ".weight"))
        put(name + ".norm.bias", get(of + ".bias"))

    put("window", get("preprocessor.featurizer.window"))
    put("mel", get("preprocessor.featurizer.fb")[0])
    front = "encoder.pre_encode."
    put("front.0.weight", get(front + "conv.0.weight").reshape(CHANNELS, 9))
    put("front.0.bias", get(front + "conv.0.bias"))
    for i, (a, b) in enumerate(((2, 3), (5, 6)), 1):
        put(f"front.{i}.dw.weight", get(f"{front}conv.{a}.weight").reshape(CHANNELS, 9).T)
        put(f"front.{i}.dw.bias", get(f"{front}conv.{a}.bias"))
        linear(f"front.{i}.pw", f"{front}conv.{b}", by=lambda n, a: put(n, a, 8))
    o = get(front + "out.weight")
    bands = o.shape[1] // CHANNELS
    row("front.out.weight", o.reshape(size, CHANNELS, bands).transpose(0, 2, 1).reshape(size, CHANNELS * bands))
    put("front.out.bias", get(front + "out.bias"))
    for i in range(layers):
        p, q = f"encoder.layers.{i}.", f"layer.{i}."
        for a, b in (("before", "feed_forward1"), ("after", "feed_forward2")):
            norm(q + a, p + "norm_" + b)
            linear(q + a + ".up", p + b + ".linear1", bias)
            linear(q + a + ".down", p + b + ".linear2", bias)
        for a, b in (("q", "linear_q"), ("k", "linear_k"), ("v", "linear_v"), ("out", "linear_out")):
            linear(q + "look." + a, p + "self_attn." + b, bias)
        linear(q + "look.far", p + "self_attn.linear_pos", False)
        put(q + "look.u", get(p + "self_attn.pos_bias_u").reshape(-1))
        put(q + "look.w", get(p + "self_attn.pos_bias_v").reshape(-1))
        norm(q + "look", p + "norm_self_att")
        norm(q + "near", p + "norm_conv")
        put(q + "norm.weight", get(p + "norm_out.weight"))
        put(q + "norm.bias", get(p + "norm_out.bias"))
        linear(q + "near.up", p + "conv.pointwise_conv1", bias)
        linear(q + "near.down", p + "conv.pointwise_conv2", bias)
        # the norm behind the convolution is a fixed scale and shift, so it goes into it
        c = p + "conv."
        s = get(c + "batch_norm.weight") / np.sqrt(get(c + "batch_norm.running_var") + 1e-5)
        b = get(c + "depthwise_conv.bias") if c + "depthwise_conv.bias" in d else 0
        put(q + "near.dw.weight", (get(c + "depthwise_conv.weight").reshape(size, -1) * s[:, None]).T)
        put(q + "near.dw.bias", (b - get(c + "batch_norm.running_mean")) * s + get(c + "batch_norm.bias"))
    put("emb", get("decoder.prediction.embed.weight")[:len(pieces)])
    for i in range(deep):
        l = "decoder.prediction.dec_rnn.lstm."
        row(f"lstm.{i}.in.weight", get(f"{l}weight_ih_l{i}"))
        put(f"lstm.{i}.in.bias", get(f"{l}bias_ih_l{i}") + get(f"{l}bias_hh_l{i}"))
        row(f"lstm.{i}.back.weight", get(f"{l}weight_hh_l{i}"))
    for a, b in (("enc", "enc"), ("dec", "pred"), ("out", "joint_net.2")):
        linear("joint." + a, "joint." + b, by=row)
    return settings, all, pieces


def scale(a, low, high):
    """The scale of each group with the smallest error. Some are better off when their largest weight is cut a little."""
    most = np.abs(a).max(-1, keepdims=True)
    most[most == 0] = 1e-9
    error = lambda s: ((np.clip(np.rint(a / s), low, high) * s - a) ** 2).sum(-1, keepdims=True)
    best = most / high
    least = error(best)
    if high < 100:
        for r in np.linspace(0.6, 1.06, 24):
            for sign in (1, -1):
                s = sign * most / -low * r
                e = error(s)
                best, least = np.where(e < least, s, best), np.where(e < least, e, least)
    return best


def small(a, bits, group):
    """The weights as whole numbers, and the scales of their groups."""
    low, high = -(1 << bits - 1), (1 << bits - 1) - 1
    rows, x = a.shape[0], np.pad(a, ((0, 0), (0, -a.shape[1] % group))).reshape(a.shape[0], -1, group)
    s = np.concatenate([scale(x[i:i + 256], low, high) for i in range(0, rows, 256)]).astype(np.float16).astype(np.float32)
    s[s == 0] = 6e-8
    return np.clip(np.rint(x / s), low, high).astype(np.int8).reshape(rows, -1), s


def laid(codes, scales, dot):
    """In panels of eight rows, see `place` in kernels.rs."""
    rows, k = codes.shape
    codes, scales = np.pad(codes, ((0, -rows % 8), (0, 0))).astype(np.uint8) & 15, np.pad(scales, ((0, -rows % 8), (0, 0)))
    x = codes.reshape(-1, 2, 4, k // 8, 2, 4) if dot else codes.reshape(-1, 4, 2, k // 16, 2, 8)
    x = x.transpose(4, 0, 3, 1, 2, 5)
    return (x[0] | x[1] << 4).tobytes(), (scales / 16).reshape(-1, 8, scales.shape[1]).transpose(0, 2, 1).astype("<f4").tobytes()


def write(path, settings, all, pieces, lay):
    with open(path, "wb") as f:
        text = lambda s: struct.pack("<H", len(s.encode())) + s.encode()
        fill = lambda n: f.write(bytes(-f.tell() % n))
        f.write(b"KEN1" + struct.pack("<I", len(settings)))
        for k, v in settings.items():
            f.write(text(k) + struct.pack("<i", v))
        f.write(struct.pack("<I", len(all)))
        for name, a, kept in all:
            f.write(text(name))
            if kept is None:
                f.write(bytes([0, a.ndim]) + struct.pack("<" + "I" * a.ndim, *a.shape))
                fill(4)
                f.write(a.astype("<f4").tobytes())
                continue
            bits, group = kept
            codes, scales = small(a, bits, group)
            if lay and bits == 4 and a.shape[1] % group == 0:
                f.write(bytes([2, 2]) + struct.pack("<III", *a.shape, group) + bytes([lay == "dot"]))
                for part in laid(codes, scales.reshape(a.shape[0], -1), lay == "dot"):
                    fill(64)
                    f.write(part)
                continue
            f.write(bytes([1, a.ndim]) + struct.pack("<II", *a.shape) + bytes([bits]) + struct.pack("<I", group) + b"\1")
            fill(4)
            if bits == 4:
                codes = (codes + 8).astype(np.uint8).reshape(-1)
                codes = codes[0::2] | codes[1::2] << 4
            f.write(codes.tobytes())
            fill(4)
            f.write(scales.reshape(-1).astype("<f2").tobytes())
        f.write(struct.pack("<I", len(pieces)))
        for p in pieces:
            f.write(text(p))
        print(path, round(f.tell() / 1e6, 1), "MB", settings)


if __name__ == "__main__":
    if len(sys.argv) < 3 or len(sys.argv) > 3 and sys.argv[3] not in ("pair", "dot"):
        sys.exit(__doc__)
    write(sys.argv[2], *model(sys.argv[1]), sys.argv[3] if len(sys.argv) > 3 else None)
