// Preserve the sealed decoder's pruning, mass merge, repeat state and LM history verbatim.
#include "../../../../scripts/stream_prior284.cpp"
#include "../../../../scripts/publish312.cpp"
#include <jni.h>
#include <memory>

namespace {
struct Line {
    std::vector<Node> trie;
    std::unique_ptr<Search> search;
    std::array<float, 8 * vocab> scores;
};
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_kiku_ml_xasr_ScratchBeam363_start(JNIEnv *env, jobject, jbyteArray bytes) {
    try {
        auto line = std::make_unique<Line>();
        if (bytes) {
            const auto size = env->GetArrayLength(bytes);
            if (!size || size % sizeof(Node) || size / sizeof(Node) > 652001) return 0;
            line->trie.resize(size / sizeof(Node));
            env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte *>(line->trie.data()));
            if (env->ExceptionCheck() || !valid(line->trie.data(), int(line->trie.size()))) return 0;
        }
        line->search = std::make_unique<Search>(bytes ? line->trie.data() : nullptr);
        return reinterpret_cast<jlong>(line.release());
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_kiku_ml_xasr_ScratchBeam363_step(JNIEnv *env, jobject, jlong ptr, jfloatArray scores, jint offset, jint size) {
    if (!ptr || !scores || offset < 0 || size <= 0 || size > 8 * vocab || size % vocab ||
        offset > env->GetArrayLength(scores) - size) return nullptr;
    auto &line = *reinterpret_cast<Line *>(ptr);
    env->GetFloatArrayRegion(scores, offset, size, line.scores.data());
    if (env->ExceptionCheck()) return nullptr;
    auto *s = line.search.get();
    if (prior284_push(s, line.scores.data(), nullptr, size / vocab, nullptr) < 0) return nullptr;
    const auto shared = search312_published(s);
    const auto &best = s->live.front().seq;
    const auto n = s->emitted.size() + best.size();
    if (n > stop || shared < 0 || size_t(shared) > n) return nullptr;
    std::array<jint, stop + 1> buffer;
    buffer[0] = shared;
    std::copy(best.begin(), best.end(), std::copy(s->emitted.begin(), s->emitted.end(), buffer.begin() + 1));
    auto result = env->NewIntArray(jsize(n + 1));
    if (result) env->SetIntArrayRegion(result, 0, jsize(n + 1), buffer.data());
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_kiku_ml_xasr_ScratchBeam363_stop(JNIEnv *, jobject, jlong ptr) {
    delete reinterpret_cast<Line *>(ptr);
}
