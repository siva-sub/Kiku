package com.kiku.pipeline.suggest

/** Punctuation is often absent in live ASR. Require concrete language cues, not generic greetings. */
internal object RegionalCues {
    private val question = Regex(
        """[？]|谁负责|由谁|什么时候|哪天|怎么做|怎么办|多少[钱天人]|是否需要|可以吗|要不要|为什么|有谁|哪一个""" +
            """|\b(siapa|bila|bagaimana|berapa|kenapa|adakah|bolehkah|macam mana|apa yang)\b""" +
            "|யார்|எப்போது|எப்படி|என்ன செய்ய|எவ்வளவு|ஏன்"
    )
    private val decision = Regex(
        "我们决定|决定在|已经确认|确定采用|最终决定|一致同意|我们同意" +
            """|\b(kami|kita) (telah |dah |sudah )?(memutuskan|bersetuju|setuju|putuskan)\b""" +
            "|முடிவு செய்தோம்|முடிவு செய்துள்ளோம்|ஒப்புக்கொண்டோம்"
    )
    fun question(lower: String): Boolean = question.containsMatchIn(lower)
    fun decision(lower: String): Boolean = lower.length >= 7 && decision.containsMatchIn(lower)
}
