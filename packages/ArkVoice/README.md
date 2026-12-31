# ArkVoice offline speech

The K60 product includes the ArkVoice APK and its model files in the product partition.
For a fresh checkout, fetch the two large ONNX models with `git lfs pull`
from the `frameworks/base` repository before building.
A product that only wants recognition can leave out the 326 MB synthesis model with
`$(call soong_config_set,arkvoice,tts,false)`; the reading service is then disabled.
Android clients can use its explicit recognition service or select ArkVoice as a TTS
engine. ArkAI uses the local recognizer unless an explicit recognition server is
configured. Its reply-level read-aloud action uses only ArkVoice.

| Function | Model | Worker threads |
| --- | --- | --- |
| Streaming Mandarin and English recognition | Zipformer bilingual 2023-02-20, INT8 encoder and joiner | Up to 4 |
| Mandarin and English synthesis | Kokoro v1.1-zh full model, speaker 3 for Mandarin and 0 for English | Up to 3 |

Before synthesis the text is prepared for reading: formatting marks and emoji are dropped,
links are shortened, and symbols, phone numbers and numbers in English text are written out.

The recognition and synthesis services use separate processes. They release native
sessions after 20 seconds of inactivity. Recognition buffers audio in memory; the
APK does not have Internet permission. The language model that produces ArkAI
replies uses ArkAI's existing chat configuration.

The prebuilt license texts and pinned artifact sources are under `models/` and
`third_party/sherpa/`. Check the model and JNI digests with `sha256sum -c SHA256SUMS`.
After installing a K60 build, test voice input and reply playback in airplane mode,
verify stop/cancel, and measure both speech processes with `dumpsys meminfo` during
cold and warm requests.
