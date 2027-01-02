# The library that listens

`lib/arm64-v8a/libkeyless.so` is TinyASR at commit `c2e03f2` with the patches here (the numbers are those of its issues) and `jni/keyless.c`. The
other three in `lib` are empty, so that Relay installs on phones where Keyless can't work.

1. In TinyASR, with a linker for `aarch64-linux-android31` from Android's NDK:
   `cargo rustc --release --offline --features c-api --target aarch64-linux-android --lib --crate-type staticlib`
   (`cargo build` makes a bigger one, without link-time optimisation.)
2. `clang --target=aarch64-linux-android31 -shared -fPIC -O2 -I include jni/keyless.c libtinyasr.a -Wl,--gc-sections -Wl,--no-undefined -Wl,-s
   -Wl,-soname,libkeyless.so -Wl,-z,max-page-size=16384 -ldl -llog -lunwind -lm -lc -o libkeyless.so`

`mac/keyless/libkeyless.dylib` is the same library for both kinds of Mac, without `keyless.c`: step 1 for `aarch64-apple-darwin` and
`x86_64-apple-darwin` with `MACOSX_DEPLOYMENT_TARGET=14.0`, then for each
`clang -dynamiclib -arch arm64 -mmacosx-version-min=14.0 -Wl,-force_load,libtinyasr.a -Wl,-exported_symbols_list,names -Wl,-dead_strip -Wl,-x
-install_name @rpath/libkeyless.dylib`, where `names` has the functions of `mac/keyless/tinyasr.h`, each with a `_` before it, and `lipo -create`.

`keyless-fit.diff` adds `tinyasr_fit`: how well a word fits a place in the sound, next to what the model hears there. Keyless needs it to tell the
user's own words from others that sound like them.

`keyless-pauses.diff` is for people who stop to think, and for the room around them. Only a third of a second is left of a pause, as the model takes a
longer one for the end of the sentence. A sentence that a silence ended is heard once more with what follows, and the event `mark` tells what belongs
between the two. And what the model isn't sure of is left out if the voice detector hears no voice there either: noise and music became words.

`keyless-english.diff` adds `keyless_english_…`: NVIDIA's Parakeet TDT, which knows only English but knows it better. It runs on TinyASR's own kernels.
Its weights stay in the file as the processor wants them, so it opens at once and takes little memory. `english.py` makes the three files from what
NVIDIA publishes: from Parakeet TDT 0.6B v2 `english-pair.ken` for phones with i8mm and for Intel Macs and `english-dot.ken` for Macs with Apple's
processors, and from Parakeet TDT-CTC 110M, with neither `pair` nor `dot`, `english-small.ken` for phones that are less fast.

`keyless-soft.diff` is for people who speak softly. The model hears them as loud as it knows voices best, which `tinyasr_session_louder` tells it, and the
voice detector as they are. The model then hears words in more noises as well, so a word is left out if there is no clear voice around it, whether the
model is sure of it or not. Only a sentence of many different words needs none.

`keyless-again.diff` is for people who stop, and go on a while later in the same place. `tinyasr_session_resume` lets a session that has finished go on, and
what follows is heard together with the end of what was said before, as after a pause. Where somebody stopped on purpose, a full stop that the model nearly
wrote counts: they were rather at the end of a sentence than in the middle of one.

The packs are not in the app. `Packs.java` and `KeylessPacks.swift` have their sizes and checksums and fetch them, packed with gzip, from the release
`keyless-1`. For a test without that, `PACKS=folder android/build.sh` puts them into the app.
