# What Keyless is built on

- **[TinyASR](https://github.com/dkaraush/tinyasr)** by Telegram turns speech into text: its library, with the changes in
  [`patches`](patches), and its language pack `bn`. [Apache License 2.0](LICENSE).
- English is heard with **[Parakeet TDT 0.6B v2](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v2)**, or on phones that are less fast with
  **[Parakeet TDT-CTC 110M](https://huggingface.co/nvidia/parakeet-tdt_ctc-110m)**, both by NVIDIA under
  [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Relay uses them with their numbers made smaller (4 bits for most of them), as
  [`english.py`](english.py) does it.
- **[Silero VAD](https://github.com/snakers4/silero-vad)** notices when somebody speaks. MIT License.
- The lists in [`lists`](lists), which write Bangla in English letters, were made from
  **[Dakshina](https://github.com/google-research-datasets/dakshina)** by Google and **[wordfreq](https://github.com/rspeer/wordfreq)** by Robyn
  Speer, both [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), **BanglaTLit** (MIT License),
  **[Aksharantar](https://huggingface.co/datasets/ai4bharat/Aksharantar)** by AI4Bharat (CC BY and CC0) and **[MUCS](https://www.openslr.org/104/)**
  ([CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)). They were changed for the way people type in chats, and the lists are under
  CC BY-SA 4.0 as well.
- How English words sound comes from the **[CMU Pronouncing Dictionary](http://www.speech.cs.cmu.edu/cgi-bin/cmudict)**, and so do the words in
  [`lists/words.bin`](lists), together with those of wordfreq:

  > Copyright (C) 1993-2015 Carnegie Mellon University. All rights reserved.
  >
  > Redistribution and use in source and binary forms, with or without
  > modification, are permitted provided that the following conditions
  > are met:
  >
  > 1. Redistributions of source code must retain the above copyright
  >    notice, this list of conditions and the following disclaimer.
  >    The contents of this file are deemed to be source code.
  >
  > 2. Redistributions in binary form must reproduce the above copyright
  >    notice, this list of conditions and the following disclaimer in
  >    the documentation and/or other materials provided with the
  >    distribution.
  >
  > This work was supported in part by funding from the Defense Advanced
  > Research Projects Agency, the Office of Naval Research and the National
  > Science Foundation of the United States of America, and by member
  > companies of the Carnegie Mellon Sphinx Speech Consortium. We acknowledge
  > the contributions of many volunteers to the expansion and improvement of
  > this dictionary.
  >
  > THIS SOFTWARE IS PROVIDED BY CARNEGIE MELLON UNIVERSITY ``AS IS'' AND
  > ANY EXPRESSED OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO,
  > THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
  > PURPOSE ARE DISCLAIMED.  IN NO EVENT SHALL CARNEGIE MELLON UNIVERSITY
  > NOR ITS EMPLOYEES BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
  > SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
  > LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
  > DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
  > THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
  > (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
  > OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
