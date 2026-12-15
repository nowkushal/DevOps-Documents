# Speech Translator (Android)

Listens through the phone microphone. When the speech is not English it is translated to English and shown as text and/or spoken with a male or female voice that matches the speaker.

| Part | Technology | API key |
|---|---|---|
| Speech to text and language detection | Whisper (base, int8) through sherpa-onnx, runs on the phone | None |
| Translation to English | Google ML Kit on-device translation | None |
| Voice output | Android text to speech, voice picked by pitch based gender guess | None |
| Background running | Foreground service of type microphone with a visible notification | None |

The only internet use is the one time download of each ML Kit language model.

## Build

Push to the `android-speech-translator` branch or run the "Build APK" workflow. The workflow downloads the speech engine and model, builds the APK and attaches `SpeechTranslator.apk` to a new release.

## Notices

Speech engine: sherpa-onnx (Apache License 2.0). Model: OpenAI Whisper (MIT License). Use the app only where every speaker has agreed to be recorded.
