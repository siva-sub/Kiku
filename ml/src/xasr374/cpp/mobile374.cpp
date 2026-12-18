// Generated privately from the sealed table: the r365 search, publication, clone and r373 midpoint.
#include "surface.cpp"
#include <jni.h>
#include <memory>

namespace {
struct Reader {
    std::vector<Node> prior;
    std::map<jlong, Search> lines;
    std::array<float, 12 * vocab> scores;
    jlong sequence = 0;
};

jintArray snapshot(JNIEnv *env, const Search &s, int fixed) {
    const auto &path = s.live.front().seq;
    const auto n = s.emitted.size() + path.size();
    if (n > stop || fixed < 0 || size_t(fixed) > n) return nullptr;
    std::array<jint, stop + 1> buffer;
    buffer[0] = fixed;
    auto p = std::copy(s.emitted.begin(), s.emitted.end(), buffer.begin() + 1);
    std::copy(path.begin(), path.end(), p);
    auto out = env->NewIntArray(jsize(n + 1));
    if (out) env->SetIntArrayRegion(out, 0, jsize(n + 1), buffer.data());
    return out;
}
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_kiku_ml_xasr_Search374_create(JNIEnv *env, jobject, jbyteArray prior) {
    if (!prior) return 0;
    try {
        const auto n = env->GetArrayLength(prior);
        if (n <= 0 || n % sizeof(Node) || n / sizeof(Node) > 652001) return 0;
        auto reader = std::make_unique<Reader>();
        reader->prior.resize(n / sizeof(Node));
        env->GetByteArrayRegion(prior, 0, n, reinterpret_cast<jbyte *>(reader->prior.data()));
        if (env->ExceptionCheck() || !valid(reader->prior.data(), int(reader->prior.size()))) return 0;
        return reinterpret_cast<jlong>(reader.release());
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_kiku_ml_xasr_Search374_begin(JNIEnv *, jobject, jlong ptr) {
    if (!ptr) return 0;
    try {
        auto &reader = *reinterpret_cast<Reader *>(ptr);
        if (reader.lines.size() >= 2 || reader.sequence == std::numeric_limits<jlong>::max()) return 0;
        const auto id = ++reader.sequence;
        reader.lines.try_emplace(id, reader.prior.data());
        return id;
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_kiku_ml_xasr_Search374_packet(JNIEnv *env, jobject, jlong ptr, jlong id,
                                       jfloatArray scores, jint count, jint mode) {
    if (!ptr || !scores || mode < 0 || mode > 2 || count < 1 || count > 8 || (mode != 2 && count != 8) ||
        env->GetArrayLength(scores) != 12 * vocab) return nullptr;
    auto &reader = *reinterpret_cast<Reader *>(ptr);
    auto found = reader.lines.find(id);
    if (found == reader.lines.end()) return nullptr;
    auto &state = found->second;
    float *repair = reader.scores.data();
    float *now = repair + 4 * vocab;
    env->GetFloatArrayRegion(scores, 0, (4 + count) * vocab, repair);
    if (env->ExceptionCheck()) return nullptr;
    // The first delivery has no pending packet. Never append the revised suffix to its old draft.
    if (state.frames && (state.frames % 8 != 4 || prior284_push(&state, repair, nullptr, 4, nullptr) < 0)) {
        return nullptr;
    }
    if (mode == 2) {
        if (prior284_push(&state, now, nullptr, count, nullptr) < 0) return nullptr;
        return snapshot(env, state, 0);
    }
    if (shared373(&state, now, nullptr) < 0) return nullptr;
    if (mode == 1) return env->NewIntArray(0); // EOF interior: do not display or search a temporary draft.
    const int fixed = search312_published(&state);
    std::unique_ptr<Search> draft(static_cast<Search *>(pending372_copy(&state)));
    if (!draft || prior284_push(draft.get(), now + 4 * vocab, nullptr, 4, nullptr) < 0) return nullptr;
    return snapshot(env, *draft, fixed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_kiku_ml_xasr_Search374_remove(JNIEnv *, jobject, jlong ptr, jlong id) {
    if (ptr) reinterpret_cast<Reader *>(ptr)->lines.erase(id);
}

extern "C" JNIEXPORT void JNICALL
Java_com_kiku_ml_xasr_Search374_destroy(JNIEnv *, jobject, jlong ptr) {
    delete reinterpret_cast<Reader *>(ptr);
}
