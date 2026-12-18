package com.kiku.pipeline.meeting

import com.kiku.core.Utterance

/**
 * A transcript-only topic for ADR-0016/0027's title chain, with zero model calls.
 *
 * Require repetition except for explicit compound subjects such as “Q4 budget”.
 * The extractor only counts visible utterances, ignores participant names and format
 * words ("sync", "standup"), and keeps the first surface form so "SSO timeline" stays as it was said.
 */
object TitleTopicExtractor {

    private val WORD = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}-]*""")
    private const val MIN_REPEATS = 2
    private const val MIN_WORD_LENGTH = 3
    private const val MAX_TITLE_CHARS = 60
    private const val MAX_TAG_CHARS = 32
    private const val MAX_TAGS = 4

    fun from(transcript: List<Utterance>, exclude: Set<String> = emptySet()): String? {
        val lines = transcript.asSequence().filter { it.droppedReason == null && !it.hiddenByUser }
            .map { it.displayText }
        return ranked(lines, exclude, allowKeywords = false).firstOrNull()?.let(::render)
    }

    /** Short meetings can still earn a tag for a literal subject. Never repeat a phrase as its component tags. */
    internal fun tags(lines: Sequence<String>, exclude: Set<String>): List<String> {
        val used = mutableSetOf<String>()
        val tags = mutableListOf<String>()
        for (surface in ranked(lines, exclude, allowKeywords = true)) {
            if (surface.length > MAX_TAG_CHARS) continue
            val words = surface.lowercase().split(' ')
            if (words.any { it in used }) continue
            used += words
            tags += render(surface)
            if (tags.size == MAX_TAGS) break
        }
        return tags
    }

    /** Specific phrases first, then words; stable frequency order breaks ties by first mention. */
    private fun ranked(lines: Sequence<String>, exclude: Set<String>, allowKeywords: Boolean): Sequence<String> {
        val excluded = DEFAULT_EXCLUDED + exclude.flatMap { name -> WORD.findAll(name.lowercase()).map { it.value } }
        val unigrams = linkedMapOf<String, Candidate>()
        val phrases = linkedMapOf<String, Candidate>()
        val qualified = linkedMapOf<String, Candidate>()
        for (line in lines) {
            // Boundaries around known Mandarin terms also handle code-switching without spaces.
            val text = if (line.any { it in '\u3400'..'\u9fff' }) HAN_TERM.replace(line) { ".${it.value}." } else line
            var previous: MatchResult? = null
            var quarter: String? = null
            for (match in WORD.findAll(text)) {
                val word = match.value.lowercase()
                if (!isTopicWord(word, excluded)) {
                    previous = null
                    quarter = null
                    continue
                }
                if (word in HAN_COMPOUNDS) phrases.add(word, match.value)
                else if (word !in QUARTERS) unigrams.add(word, match.value)
                if (previous != null && !previous.value.equals(word, ignoreCase = true) &&
                    text.substring(previous.range.last + 1, match.range.first).isBlank()) {
                    val pair = "${previous.value} ${match.value}"
                    phrases.add(pair.lowercase(), pair)
                    if (quarter != null && word in SUBJECTS) {
                        val phrase = "$quarter $pair"
                        qualified.add(phrase.lowercase(), phrase)
                    }
                    quarter = previous.value.takeIf { it.lowercase() in QUARTERS }
                } else quarter = null
                previous = match
            }
        }
        val subjects = qualified.values.asSequence() + phrases.values.asSequence()
        val repeated = subjects.filter { it.count >= MIN_REPEATS }.sortedByDescending { it.count }
        val words = unigrams.values.asSequence().filter { it.count >= MIN_REPEATS }.sortedByDescending { it.count }
        val explicit = subjects.filter { it.count == 1 && it.isCompound() }
        val keywords = unigrams.values.asSequence().filter {
            allowKeywords && it.count == 1 && it.surface.lowercase() in SUBJECTS
        }
        return (repeated + words + explicit + keywords).map { it.surface }
    }

    private fun Candidate.isCompound(): Boolean {
        val key = surface.lowercase()
        if (key in COMPOUNDS) return true
        return key.substringBefore(' ') in QUARTERS && key.substringAfter(' ').split(' ').all { it in SUBJECTS }
    }

    private fun isTopicWord(lower: String, excluded: Set<String>): Boolean {
        val longEnough = lower.length >= MIN_WORD_LENGTH || lower in SUBJECTS || lower in QUARTERS
        return longEnough && lower.any { it.isLetter() } && lower !in STOPWORDS &&
            lower !in GENERIC_TOPICS && lower !in excluded
    }

    private fun render(surface: String): String =
        surface.take(MAX_TITLE_CHARS).trim().replaceFirstChar { if (it.isLowerCase()) it.uppercaseChar() else it }

    private fun MutableMap<String, Candidate>.add(key: String, surface: String) {
        getOrPut(key) { Candidate(surface) }.count++
    }

    private class Candidate(val surface: String) {
        var count = 0
    }

    // Only exact mentions qualify for single-use tags. Keep the spoken term, not a translated category.
    private val HAN_COMPOUNDS = setOf(
        "旅行预算", "旅行預算", "项目预算", "專案預算", "产品发布", "產品發佈", "生日派对", "生日派對",
        "机票预订", "機票預訂", "家庭旅行", "工作面试", "工作面試", "客户反馈", "客戶反饋"
    )
    private val COMPOUNDS = HAN_COMPOUNDS + setOf(
        "flight booking", "hotel booking", "family trip", "birthday party", "dinner plans", "job interview",
        "travel budget", "school fees", "product launch", "security review", "customer feedback", "api migration",
        "makan malam", "tiket penerbangan", "cuti sekolah", "temu janji", "yuran sekolah", "bajet projek",
        "ரயில் பயணம்", "விமான டிக்கெட்", "பிறந்தநாள் விழா", "இரவு உணவு", "பள்ளி கட்டணம்", "திட்ட பட்ஜெட்"
    )
    private val HAN_SUBJECTS = HAN_COMPOUNDS + setOf(
        "旅行", "机票", "機票", "酒店", "学校", "學校", "晚餐", "电影", "電影", "音乐", "音樂", "生日",
        "预算", "預算", "招聘", "安全", "定价", "定價", "价格", "價格", "续约", "續約", "路线图", "路線圖",
        "客户", "客戶", "财务", "財務", "销售", "銷售", "合同", "合約", "设计", "設計", "产品", "產品",
        "测试", "測試", "上线", "上線", "发布", "發佈", "培训", "培訓", "营销", "行銷", "项目", "專案"
    )
    private val HAN_TERM = Regex(HAN_SUBJECTS.joinToString("|"))
    private val QUARTERS = setOf("q1", "q2", "q3", "q4")
    private val SUBJECTS = HAN_SUBJECTS + setOf(
        "travel", "flight", "hotel", "vacation", "birthday", "dinner", "school", "music", "movie", "interview",
        "percutian", "sekolah", "penerbangan", "muzik", "filem", "பயணம்", "பள்ளி", "இசை", "திரைப்படம்",
        "pricing", "price", "customer", "renewal", "budget", "revenue", "finance", "funding", "sales", "marketing", "security",
        "privacy", "compliance", "incident", "outage", "support", "feedback", "roadmap", "launch", "release",
        "design", "research", "testing", "deployment", "migration", "rollout", "deadline", "contract", "invoice",
        "hiring", "recruitment", "onboarding", "training", "retention", "churn", "sso", "api", "ai", "ux",
        "bajet", "belanjawan", "harga", "jualan", "kewangan", "pemasaran", "pelanggan", "keselamatan",
        "projek", "kontrak", "pelancaran", "latihan", "pengambilan", "ujian", "jadual",
        "பட்ஜெட்", "செலவு", "விலை", "விற்பனை", "நிதி", "வருவாய்", "பாதுகாப்பு", "வாடிக்கையாளர்",
        "திட்டம்", "ஒப்பந்தம்", "பயிற்சி", "சோதனை", "வடிவமைப்பு", "வெளியீடு", "வேலைவாய்ப்பு"
    )

    /** Format words and filler, so a title does not say what kind of meeting it was instead of what it was about. */
    private val GENERIC_TOPICS = setOf(
        "meeting", "meetings", "call", "calls", "sync", "syncs", "chat", "chats", "huddle", "huddles",
        "standup", "standups", "catchup", "checkin", "update", "updates", "weekly", "daily", "monthly", "quarterly"
    )

    private val STOPWORDS = setOf(
        "a", "an", "the", "and", "or", "but", "if", "so", "to", "of", "in", "on", "at", "for", "with", "from",
        "by", "as", "is", "are", "was", "were", "be", "been", "being", "do", "does", "did", "have", "has", "had",
        "will", "would", "can", "could", "should", "may", "might", "must", "we", "you", "they", "he", "she", "it",
        "i", "me", "my", "our", "your", "their", "this", "that", "these", "those", "there", "here", "what",
        "which", "who", "whom", "when", "where", "why", "how", "not", "no", "yes", "ok", "okay", "just", "like",
        "really", "actually", "maybe", "think", "thinks", "thought", "know", "knows", "need", "needs", "want",
        "wants", "going", "gonna", "get", "got", "make", "makes", "made", "say", "says", "said", "let", "lets",
        "put", "take", "takes", "today", "tomorrow", "yesterday", "now", "then", "also", "about", "into", "over",
        "under", "again", "still", "very", "more", "most", "some", "any", "all", "one", "two", "three", "first",
        "next", "last", "new", "good", "bad", "sure", "right", "well", "thing", "things", "stuff", "kind", "sort",
        "bit", "lot", "send", "sends", "sent", "confirm", "confirms", "check", "checks", "talk", "talks",
        "discuss", "discusses", "ask", "asks", "answer", "answers", "work", "works", "wait", "waits", "come",
        "comes", "go", "goes", "look", "looks", "keep", "keeps", "use", "uses", "meet", "meets", "start", "starts",
        "end", "ends", "finish", "finishes", "done", "open", "opens", "close", "closes", "blocked",
        "hello", "hey", "bye", "welcome", "everyone", "thanks", "thank", "please", "yeah", "yep", "great",
        "morning", "afternoon", "evening", "hear", "team", "conversation", "discussion", "catch-up", "check-in",
        "selamat", "pagi", "semua", "petang", "வணக்கம்", "எல்லாருக்கும்", "பற்றி", "பேசலாம்",
        "大家早上好", "早上好", "我们今天讨论", "我們今天討論", "今天我们讨论", "今天我們討論",
        "hmm", "umm", "uhh", "don", "didn", "doesn", "isn", "wasn", "won", "something", "anything",
        "mean", "alright", "absolutely", "exactly", "definitely", "basically", "probably", "pretty", "whatever",
        "saya", "kami", "anda", "kita", "yang", "dan", "atau", "untuk", "dengan", "ada", "ini", "itu", "boleh",
        "akan", "perlu", "tidak", "sudah", "mesyuarat", "hari", "bincang", "terima", "kasih", "baik",
        "நாம்", "நான்", "நீங்கள்", "இந்த", "அந்த", "ஒரு", "மற்றும்", "இன்று", "கூட்டம்", "நன்றி", "சரி", "தேவை",
        "我们讨论", "我们", "我们的", "今天讨论", "這個", "这个", "大家好", "谢谢大家", "謝謝大家",
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october",
        "november", "december"
    )

    private val DEFAULT_EXCLUDED = setOf("you", "them", "unknown", "speaker")
}
