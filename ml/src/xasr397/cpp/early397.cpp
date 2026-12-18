// Keep the existing search, caps and wire format unmodified. Give this opt-in build its own JNI namespace.
#define Java_com_kiku_ml_xasr_Search374_create Java_com_kiku_ml_xasr_Tail397_create
#define Java_com_kiku_ml_xasr_Search374_destroy Java_com_kiku_ml_xasr_Tail397_destroy
#define Java_com_kiku_ml_xasr_Search374_begin Java_com_kiku_ml_xasr_Tail397_begin
#define Java_com_kiku_ml_xasr_Search374_packet Java_com_kiku_ml_xasr_Tail397_packet
#define Java_com_kiku_ml_xasr_Search374_remove Java_com_kiku_ml_xasr_Tail397_remove
#include "../../xasr374/cpp/mobile374.cpp"

extern "C" JNIEXPORT jintArray JNICALL
Java_com_kiku_ml_xasr_Tail397_propose(JNIEnv *env, jobject, jlong ptr, jlong id, jfloatArray scores) {
    if (!ptr || !scores || env->GetArrayLength(scores) != 12 * vocab) return nullptr;
    auto &reader = *reinterpret_cast<Reader *>(ptr);
    auto found = reader.lines.find(id);
    if (found == reader.lines.end() || found->second.frames % 8 != 4) return nullptr;
    // Only the four replacement rows are real evidence about the old draft. Ignore every new output row.
    auto *repair = reader.scores.data();
    env->GetFloatArrayRegion(scores, 0, 4 * vocab, repair);
    if (env->ExceptionCheck()) return nullptr;
    std::unique_ptr<Search> fork(static_cast<Search *>(pending372_copy(&found->second)));
    if (!fork || prior284_push(fork.get(), repair, nullptr, 4, nullptr) < 0) return nullptr;
    return snapshot(env, *fork, 0);
}
