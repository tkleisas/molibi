# Data licenses and attribution

All offline language data shipped with **μολύβι** comes from open sources and
is redistributed under the licenses below. The app's About screen (planned)
and this file provide the required attribution.

## Greek spell dictionary — `data/spell/el_GR.{aff,dic}`

- Source: [LibreOffice dictionaries](https://github.com/LibreOffice/dictionaries) (`el_GR`)
- License: **LGPL-3.0 / MPL-2.0** (dual)
- Attribution: Greek spell-check dictionary © its contributors; see the file
  headers inside the `.aff`/`.dic` files.
- Note: converted from ISO-8859-7 to UTF-8 at data-prep time (encoding only;
  content unchanged).

## English spell dictionary — `data/spell/en_US.{aff,dic}`

- Source: [LibreOffice dictionaries](https://github.com/LibreOffice/dictionaries) (`en`, SCOWL-based)
- License: permissive (SCOWL/BSD-style); see the file headers.
- Attribution: SCOWL and the contributors listed in the dictionary headers.

## Greek dictionary & thesaurus — `data/greek/lexicon.json`

- Source: the [Greek Wiktionary](https://el.wiktionary.org) XML dump
  (https://dumps.wikimedia.org/elwiktionary/)
- License: **CC BY-SA 4.0** (https://creativecommons.org/licenses/by-sa/4.0/)
- Attribution: Wiktionary contributors.
- Built by `tools/LexiconBuild` (definitions and synonyms extracted from
  wikitext; rerun with a fresh dump to update).

## English dictionary & thesaurus — `data/wordnet/dict/*.gz`

- Source: [WordNet 3.1](https://wordnet.princeton.edu/) (Princeton University),
  `wn3.1.dict.tar.gz`
- License: WordNet license (permissive, requires the notice); see
  https://wordnet.princeton.edu/license-and-commercial-use
- Attribution: WordNet 3.1 Copyright 2011 by Princeton University.
- Note: files gzipped at data-prep time (content unchanged).

## Offline speech-to-text model — `data/models/cohere-nano/*.gguf` (optional)

- Source: [Cohere Transcribe 2 Nano](https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano)
  (450M parameters, Apache-2.0, 14 languages including Greek and English;
  clean or verbatim transcripts, word timestamps not shipped).
- GGUF conversion: [handy-computer/cohere-transcribe-2.0-nano-gguf](https://huggingface.co/handy-computer/cohere-transcribe-2.0-nano-gguf)
  — `cohere-transcribe-2.0-nano-Q8_0.gguf` (~528 MB), saved as
  `data/models/cohere-nano/cohere-nano-Q8_0.gguf`.
- Runtime: [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp)
  release 0.6.0 (MIT) + the small C ABI wrapper in `native/cohere/`. Build it
  with `tools/build-native-cohere.sh desktop` and
  `tools/build-native-cohere.sh android arm64-v8a`; the resulting native
  libraries are not committed. Without a model the app builds fine and
  dictation reports that no model is installed. Download with
  `tools/download-cohere-model.ps1`.
- License: **Apache-2.0** (weights, Cohere Labs) + **MIT** (transcribe.cpp).
- Attribution: Cohere Transcribe 2 Nano © Cohere Labs.

## Offline text-to-speech model — `data/models/supertonic-3{,-int8}/` (optional)

- Source: [Supertonic 3](https://huggingface.co/supertone-oss-archive/supertonic-3)
  — 99M-parameter on-device TTS from Supertone, 31 languages (Greek and
  English included), 44.1 kHz mono output, 10 preset voices (`F1–F5`, `M1–M5`,
  default `F2`).
- Desktop fp32: upstream ONNX assets (`onnx/*.onnx`, `tts.json`,
  `unicode_indexer.json`, `voice_styles/*.json`), ~383 MB.
- Android int8: [sherpa-onnx-supertonic-3-tts-int8](https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11)
  ONNX graphs (~141 MB) with the upstream metadata and voice styles.
- Runtime: [Microsoft.ML.OnnxRuntime](https://onnxruntime.ai/) (MIT) and the
  in-app C# pipeline `SupertonicTtsEngine` (no Python required).
  Download with `tools/download-supertonic-model.ps1`.
- License: weights **OpenRAIL-M** (Supertone Inc.; attribution + use-based
  restrictions), Supertonic code **MIT**, ONNX Runtime **MIT**.
- Attribution: Supertonic 3 © Supertone Inc.

## Software components

- WeCantSpell.Hunspell — MIT
- SkiaSharp — MIT
- Avalonia — MIT
- Microsoft.ML.OnnxRuntime — MIT
- transcribe.cpp — MIT
- NAudio — MIT
- SharpCompress — MIT (build tooling only)

## Rebuilding the lexicon

```
# download a fresh dump:
curl -L -o data/greek/elwiktionary.xml.bz2 \
  https://dumps.wikimedia.org/elwiktionary/latest/elwiktionary-latest-pages-articles.xml.bz2
dotnet run --project tools/LexiconBuild -- data/greek/elwiktionary.xml.bz2 data/greek/lexicon.json
```
