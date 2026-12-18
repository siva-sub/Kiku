# Kiku ships no obfuscation yet (isMinifyEnabled = false). When it is enabled, the rules that will matter are:
#   - keep the sherpa-onnx JNI bindings (com.k2fsa.sherpa.onnx.**) — they are called from native code by name
#   - keep the Shizuku user-service AIDL stubs (ADR-0003, Privileged tier)
#   - keep the RecognitionService entry point (ADR-0022) — the system binds it by component name
