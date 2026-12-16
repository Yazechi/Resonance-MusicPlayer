package com.resonance.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Full-script lyric transliterator (zero Gemini, zero dependencies):
 * - Online keyless transliteration via Google Translate dt=rm (100% accurate Kanji/Pinyin/Hangul/Cyrillic/Thai/etc.)
 * - Instant offline fallback: Hangul decomposition, complete Hepburn Kana, and common Kanji/Pinyin
 */
object Romanizer {
    private val onlineCache = ConcurrentHashMap<String, List<String>>()

    fun hasNonLatinScript(text: String): Boolean {
        for (ch in text) {
            val c = ch.code
            if (c in 0x0370..0x03FF || c in 0x0400..0x052F || c in 0x0590..0x06FF ||
                c in 0x0900..0x0D7F || c in 0x0E00..0x0E7F ||
                c in 0x1100..0x11FF || c in 0x3040..0x30FF ||
                c in 0x3130..0x318F || c in 0x3400..0x9FFF || c in 0xAC00..0xD7A3
            ) return true
        }
        return false
    }

    fun getCachedOnline(cacheKey: String, expectedSize: Int): List<String>? {
        val hit = onlineCache[cacheKey] ?: return null
        return if (hit.size == expectedSize) hit else null
    }

    suspend fun romanizeLinesOnline(lines: List<String>, cacheKey: String = ""): List<String> =
        withContext(Dispatchers.IO) {
            if (lines.isEmpty()) return@withContext emptyList()
            val key = cacheKey.ifBlank { "${lines.size}:${lines.firstOrNull().orEmpty().hashCode()}" }
            onlineCache[key]?.let { if (it.size == lines.size) return@withContext it }

            val out = MutableList(lines.size) { "" }
            val targets = lines.indices.filter { hasNonLatinScript(lines[it]) }
            if (targets.isEmpty()) return@withContext out

            val chunks = mutableListOf<List<Pair<Int, String>>>()
            var cur = mutableListOf<Pair<Int, String>>()
            var curLen = 0
            for (idx in targets) {
                val clean = lines[idx].replace("\r", "").replace("\n", " ").trim()
                if (cur.size >= 20 || (cur.isNotEmpty() && curLen + clean.length + 1 > 1000)) {
                    chunks.add(cur)
                    cur = mutableListOf()
                    curLen = 0
                }
                cur.add(idx to clean)
                curLen += clean.length + 1
            }
            if (cur.isNotEmpty()) chunks.add(cur)

            var anyHit = false
            for (chunk in chunks) {
                val joined = chunk.joinToString("\n") { it.second }
                val block = fetchTranslateRm(joined)
                if (!block.isNullOrBlank()) {
                    val split = block.replace("\r", "").split("\n")
                    if (split.size == chunk.size) {
                        anyHit = true
                        for (i in chunk.indices) {
                            val r = split[i].trim()
                            out[chunk[i].first] = if (r.isNotBlank() && r != chunk[i].second) r else romanize(chunk[i].second)
                        }
                        continue
                    }
                    // Sub-chunk fallback for exact alignment
                    var s = 0
                    while (s < chunk.size) {
                        val sub = chunk.subList(s, minOf(s + 5, chunk.size))
                        val subBlock = fetchTranslateRm(sub.joinToString("\n") { it.second })
                        val subSplit = subBlock?.replace("\r", "")?.split("\n")
                        if (subSplit != null && subSplit.size == sub.size) {
                            anyHit = true
                            for (j in sub.indices) {
                                val r = subSplit[j].trim()
                                out[sub[j].first] = if (r.isNotBlank() && r != sub[j].second) r else romanize(sub[j].second)
                            }
                        } else {
                            for (item in sub) {
                                val single = fetchTranslateRm(item.second)?.replace("\n", " ")?.trim().orEmpty()
                                if (single.isNotBlank() && single != item.second) {
                                    anyHit = true
                                    out[item.first] = single
                                } else {
                                    out[item.first] = romanize(item.second)
                                }
                            }
                        }
                        s += 5
                    }
                } else {
                    for (item in chunk) {
                        out[item.first] = romanize(item.second)
                    }
                }
            }

            if (anyHit) {
                if (onlineCache.size > 100) onlineCache.clear()
                onlineCache[key] = out
            }
            out
        }

    private fun fetchTranslateRm(text: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=en&dt=rm")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5500
                readTimeout = 6500
                doOutput = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                setRequestProperty("Accept", "application/json")
            }
            val body = "q=" + URLEncoder.encode(text, "UTF-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val raw = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val root = JSONArray(raw)
            val segs = root.optJSONArray(0) ?: return null
            val sb = StringBuilder()
            for (i in 0 until segs.length()) {
                val seg = segs.optJSONArray(i) ?: continue
                val rm = if (!seg.isNull(3)) seg.optString(3, "") else ""
                if (rm.isNotBlank()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(rm)
                }
            }
            if (sb.isEmpty()) {
                for (i in 0 until segs.length()) {
                    val seg = segs.optJSONArray(i) ?: continue
                    val rm = if (!seg.isNull(2)) seg.optString(2, "") else ""
                    if (rm.isNotBlank()) {
                        if (sb.isNotEmpty()) sb.append('\n')
                        sb.append(rm)
                    }
                }
            }
            sb.toString().ifBlank { null }
        } catch (_: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    // Korean Revised Romanization Jamo tables
    private val HANGUL_INITIAL = arrayOf(
        "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s",
        "ss", "", "j", "jj", "ch", "k", "t", "p", "h"
    )
    private val HANGUL_MEDIAL = arrayOf(
        "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa",
        "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i"
    )
    private val HANGUL_FINAL = arrayOf(
        "", "k", "k", "k", "n", "n", "n", "t", "l", "l",
        "l", "l", "l", "l", "l", "l", "m", "p", "p", "t",
        "t", "ng", "t", "t", "k", "t", "p", "t"
    )

    // Japanese 2-character Kana digraphs (Hiragana + Katakana)
    private val KANA_DIGRAPHS = mapOf(
        "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo",
        "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho",
        "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho",
        "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo",
        "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
        "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo",
        "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
        "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
        "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo",
        "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo",
        "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
        "キャ" to "kya", "キュ" to "kyu", "キョ" to "kyo",
        "シャ" to "sha", "シュ" to "shu", "ショ" to "sho",
        "チャ" to "cha", "チュ" to "chu", "チョ" to "cho",
        "ニャ" to "nya", "ニュ" to "nyu", "ニョ" to "nyo",
        "ヒャ" to "hya", "ヒュ" to "hyu", "ヒョ" to "hyo",
        "ミャ" to "mya", "ミュ" to "myu", "ミョ" to "myo",
        "リャ" to "rya", "リュ" to "ryu", "リョ" to "ryo",
        "ギャ" to "gya", "ギュ" to "gyu", "ギョ" to "gyo",
        "ジャ" to "ja", "ジュ" to "ju", "ジョ" to "jo",
        "ビャ" to "bya", "ビュ" to "byu", "ビョ" to "byo",
        "ピャ" to "pya", "ピュ" to "pyu", "ピョ" to "pyo",
        "ティ" to "ti", "ディ" to "di", "トゥ" to "tu", "ドゥ" to "du",
        "ファ" to "fa", "フィ" to "fi", "フェ" to "fe", "フォ" to "fo",
        "ヴァ" to "va", "ヴィ" to "vi", "ヴェ" to "ve", "ヴォ" to "vo",
        "ウィ" to "wi", "ウェ" to "we", "ウォ" to "wo",
        "チェ" to "che", "シェ" to "she", "ジェ" to "je", "ツァ" to "tsa"
    )

    // Complete single Hiragana + Katakana Hepburn map
    private val KANA_SINGLE = mapOf(
        'あ' to "a", 'い' to "i", 'う' to "u", 'え' to "e", 'お' to "o",
        'か' to "ka", 'き' to "ki", 'く' to "ku", 'け' to "ke", 'こ' to "ko",
        'さ' to "sa", 'し' to "shi", 'す' to "su", 'せ' to "se", 'そ' to "so",
        'た' to "ta", 'ち' to "chi", 'つ' to "tsu", 'て' to "te", 'と' to "to",
        'な' to "na", 'に' to "ni", 'ぬ' to "nu", 'ね' to "ne", 'の' to "no",
        'は' to "ha", 'ひ' to "hi", 'ふ' to "fu", 'へ' to "he", 'ほ' to "ho",
        'ま' to "ma", 'み' to "mi", 'む' to "mu", 'め' to "me", 'も' to "mo",
        'や' to "ya", 'ゆ' to "yu", 'よ' to "yo",
        'ら' to "ra", 'り' to "ri", 'る' to "ru", 'れ' to "re", 'ろ' to "ro",
        'わ' to "wa", 'を' to "o", 'ん' to "n",
        'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gu", 'げ' to "ge", 'ご' to "go",
        'ざ' to "za", 'じ' to "ji", 'ず' to "zu", 'ぜ' to "ze", 'ぞ' to "zo",
        'だ' to "da", 'ぢ' to "ji", 'づ' to "zu", 'で' to "de", 'ど' to "do",
        'ば' to "ba", 'び' to "bi", 'ぶ' to "bu", 'べ' to "be", 'ぼ' to "bo",
        'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pu", 'ぺ' to "pe", 'ぽ' to "po",
        'ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o",
        'ゃ' to "ya", 'ゅ' to "yu", 'ょ' to "yo", 'ゎ' to "wa",
        'ア' to "a", 'イ' to "i", 'ウ' to "u", 'エ' to "e", 'オ' to "o",
        'カ' to "ka", 'キ' to "ki", 'ク' to "ku", 'ケ' to "ke", 'コ' to "ko",
        'サ' to "sa", 'シ' to "shi", 'ス' to "su", 'セ' to "se", 'ソ' to "so",
        'タ' to "ta", 'チ' to "chi", 'ツ' to "tsu", 'テ' to "te", 'ト' to "to",
        'ナ' to "na", 'ニ' to "ni", 'ヌ' to "nu", 'ネ' to "ne", 'ノ' to "no",
        'ハ' to "ha", 'ヒ' to "hi", 'フ' to "fu", 'ヘ' to "he", 'ホ' to "ho",
        'マ' to "ma", 'ミ' to "mi", 'ム' to "mu", 'メ' to "me", 'モ' to "mo",
        'ヤ' to "ya", 'ユ' to "yu", 'ヨ' to "yo",
        'ラ' to "ra", 'リ' to "ri", 'ル' to "ru", 'レ' to "re", 'ロ' to "ro",
        'ワ' to "wa", 'ヲ' to "o", 'ン' to "n",
        'ガ' to "ga", 'ギ' to "gi", 'グ' to "gu", 'ゲ' to "ge", 'ゴ' to "go",
        'ザ' to "za", 'ジ' to "ji", 'ズ' to "zu", 'ゼ' to "ze", 'ゾ' to "zo",
        'ダ' to "da", 'ヂ' to "ji", 'ヅ' to "zu", 'デ' to "de", 'ド' to "do",
        'バ' to "ba", 'ビ' to "bi", 'ブ' to "bu", 'ベ' to "be", 'ボ' to "bo",
        'パ' to "pa", 'ピ' to "pi", 'プ' to "pu", 'ペ' to "pe", 'ポ' to "po",
        'ァ' to "a", 'ィ' to "i", 'ゥ' to "u", 'ェ' to "e", 'ォ' to "o",
        'ャ' to "ya", 'ュ' to "yu", 'ョ' to "yo", 'ヴ' to "vu"
    )

    // Common 2-character J-Pop Kanji compounds
    private val JP_COMPOUNDS = mapOf(
        "世界" to "sekai", "太陽" to "taiyou", "部屋" to "heya", "彼女" to "kanojo",
        "本当" to "hontou", "笑顔" to "egao", "未来" to "mirai", "奇跡" to "kiseki",
        "約束" to "yakusoku", "記憶" to "kioku", "言葉" to "kotoba", "今日" to "kyou",
        "明日" to "ashita", "昨日" to "kinou", "季節" to "kisetsu", "永遠" to "eien",
        "気持" to "kimo", "大事" to "daiji", "一人" to "hitori", "二人" to "futari",
        "星空" to "hoshizora", "青空" to "aozora", "秘密" to "himitsu", "希望" to "kibou"
    )

    // ~250 high-frequency J-Pop / Anime lyric Kanji readings
    private val JP_KANJI = mapOf(
        '愛' to "ai", '恋' to "koi", '心' to "kokoro", '夢' to "yume", '君' to "kimi",
        '僕' to "boku", '私' to "watashi", '俺' to "ore", '今' to "ima", '時' to "toki",
        '日' to "hi", '夜' to "yoru", '朝' to "asa", '空' to "sora", '星' to "hoshi",
        '月' to "tsuki", '光' to "hikari", '闇' to "yami", '風' to "kaze", '雨' to "ame",
        '雪' to "yuki", '花' to "hana", '海' to "umi", '夏' to "natsu", '春' to "haru",
        '秋' to "aki", '冬' to "fuyu", '涙' to "namida", '声' to "koe", '歌' to "uta",
        '音' to "oto", '色' to "iro", '世' to "yo", '界' to "kai",
        '手' to "te", '目' to "me", '瞳' to "hitomi", '顔' to "kao", '胸' to "mune",
        '息' to "iki", '命' to "inochi", '生' to "i", '死' to "shi", '笑' to "wara",
        '泣' to "na", '見' to "mi", '聞' to "ki", '言' to "i", '思' to "omo",
        '想' to "omo", '忘' to "wasu", '覚' to "obo", '知' to "shi", '分' to "wa",
        '信' to "shin", '待' to "ma", '会' to "a", '行' to "i", '来' to "ku",
        '帰' to "kae", '走' to "hashi", '歩' to "aru", '飛' to "to", '落' to "o",
        '消' to "ki", '残' to "noko", '変' to "ka", '終' to "o", '始' to "haji",
        '続' to "tsuzu", '届' to "todo", '抱' to "da", '触' to "fu", '離' to "hana",
        '繋' to "tsuna", '守' to "mamo", '願' to "nega", '祈' to "ino", '叫' to "sake",
        '呼' to "yo", '探' to "saga", '見' to "mi", '迷' to "mayo", '揺' to "yu",
        '輝' to "kagaya", '燃' to "mo", '溶' to "to", '凍' to "koo", '咲' to "sa",
        '散' to "chi", '流' to "naga", '降' to "fu", '晴' to "ha", '曇' to "kumo",
        '雲' to "kumo", '虹' to "niji", '太' to "tai", '陽' to "hi", '影' to "kage",
        '道' to "michi", '街' to "machi", '町' to "machi", '駅' to "eki", '家' to "ie",
        '部' to "he", '屋' to "ya", '窓' to "mado", '扉' to "tobira", '鍵' to "kagi", '鏡' to "kagami",
        '傘' to "kasa", '靴' to "kutsu", '翼' to "tsubasa", '羽' to "hane", '鳥' to "tori",
        '猫' to "neko", '人' to "hito", '誰' to "dare", '何' to "nani", '僕' to "boku",
        '彼' to "kare", '女' to "onna", '男' to "otoko", '子' to "ko",
        '友' to "tomo", '神' to "kami", '天' to "ten", '地' to "chi", '山' to "yama",
        '川' to "kawa", '森' to "mori", '木' to "ki", '葉' to "ha", '水' to "mizu",
        '火' to "hi", '炎' to "honoo", '氷' to "koori", '砂' to "suna", '波' to "nami",
        '白' to "shiro", '黒' to "kuro", '赤' to "aka", '青' to "ao", '蒼' to "ao",
        '藍' to "ai", '黄' to "ki", '緑' to "midori", '紫' to "murasaki", '銀' to "gin",
        '金' to "kin", '桜' to "sakura", '薔' to "ba", '薇' to "ra", '向' to "mu",
        '前' to "mae", '後' to "ato", '先' to "saki", '中' to "naka", '外' to "soto",
        '上' to "ue", '下' to "shita", '右' to "migi", '左' to "hidari", '隣' to "tonari",
        '側' to "soba", '傍' to "soba", '遠' to "too", '近' to "chika", '高' to "taka",
        '深' to "fuka", '広' to "hiro", '狭' to "sema", '長' to "naga", '短' to "mijika",
        '強' to "tsuyo", '弱' to "yowa", '優' to "yasa", '甘' to "ama", '苦' to "niga",
        '痛' to "ita", '悲' to "kana", '寂' to "sabi", '淋' to "sabi", '嬉' to "ure",
        '楽' to "tano", '幸' to "shiawa", '怖' to "kowa", '美' to "utsuku", '綺' to "ki",
        '麗' to "rei", '好' to "su", '嫌' to "kira", '大' to "oo", '小' to "chii",
        '新' to "atara", '古' to "furu", '若' to "waka", '早' to "haya", '遅' to "oso",
        '熱' to "atsu", '冷' to "tsume", '暖' to "atata", '温' to "atata", '明' to "aka",
        '暗' to "kura", '静' to "shizu", '騒' to "sawa", '真' to "ma", '嘘' to "uso",
        '本' to "hon", '当' to "tou", '言' to "koto", '葉' to "ba",
        '記' to "ki", '憶' to "oku", '約' to "yaku", '束' to "soku", '秘' to "hi",
        '密' to "mitsu", '奇' to "ki", '跡' to "seki", '希' to "ki", '望' to "bou",
        '未' to "mi", '来' to "rai", '過' to "ka", '去' to "ko", '永' to "ei",
        '遠' to "en", '瞬' to "shun", '間' to "kan", '秒' to "byou", '分' to "fun",
        '年' to "nen", '歳' to "sai", '季' to "ki", '節' to "setsu", '明' to "a",
        '昨' to "saku", '毎' to "mai", '全' to "sube", '全' to "zen", '一' to "ichi",
        '二' to "ni", '三' to "san", '四' to "yon", '五' to "go", '六' to "roku",
        '七' to "nana", '八' to "hachi", '九' to "kyuu", '十' to "juu", '百' to "hyaku",
        '千' to "sen", '万' to "man", '零' to "zero", '無' to "mu", '有' to "a",
        '気' to "ki", '持' to "mo", '感' to "kan", '情' to "jou", '傷' to "kizu",
        '罪' to "tsumi", '罰' to "batsu", '声' to "koe", '響' to "hibi", '踊' to "odo",
        '眠' to "nemu", '覚' to "sa", '起' to "o", '立' to "ta", '座' to "suwa",
        '逃' to "ni", '追' to "o", '越' to "ko", '渡' to "wata", '描' to "ega",
        '書' to "ka", '読' to "yo", '送' to "oku", '贈' to "oku", '受' to "u",
        '取' to "to", '失' to "ushina", '見' to "mi", '隠' to "kaku", '包' to "tsutsu",
        '開' to "hira", '閉' to "to", '結' to "musu", '解' to "hodo", '切' to "ki",
        '割' to "wa", '壊' to "kowa", '崩' to "kuzu", '救' to "suku", '助' to "tasu",
        '許' to "yuru", '謝' to "ayama", '怒' to "oko", '焦' to "ase", '震' to "furu",
        '鼓' to "ko", '動' to "dou", '血' to "chi", '体' to "karada", '指' to "yubi",
        '唇' to "kuchibiru", '髪' to "kami", '肩' to "kata", '背' to "se", '足' to "ashi"
    )

    // ~250 high-frequency C-Pop Mandarin Pinyin characters
    private val ZH_PINYIN = mapOf(
        '我' to "wo", '你' to "ni", '他' to "ta", '她' to "ta", '它' to "ta",
        '们' to "men", '們' to "men", '的' to "de", '了' to "le", '在' to "zai",
        '是' to "shi", '不' to "bu", '有' to "you", '这' to "zhe", '這' to "zhe",
        '那' to "na", '和' to "he", '与' to "yu", '與' to "yu", '就' to "jiu",
        '也' to "ye", '都' to "dou", '还' to "hai", '還' to "hai", '又' to "you",
        '再' to "zai", '很' to "hen", '太' to "tai", '最' to "zui", '更' to "geng",
        '会' to "hui", '會' to "hui", '能' to "neng", '要' to "yao", '想' to "xiang",
        '去' to "qu", '来' to "lai", '來' to "lai", '到' to "dao", '走' to "zou",
        '回' to "hui", '看' to "kan", '见' to "jian", '見' to "jian", '听' to "ting",
        '聽' to "ting", '说' to "shuo", '說' to "shuo", '问' to "wen", '問' to "wen",
        '给' to "gei", '給' to "gei", '让' to "rang", '讓' to "rang", '把' to "ba",
        '被' to "bei", '对' to "dui", '對' to "dui", '为' to "wei", '為' to "wei",
        '从' to "cong", '從' to "cong", '向' to "xiang", '里' to "li", '裡' to "li",
        '中' to "zhong", '上' to "shang", '下' to "xia", '前' to "qian", '后' to "hou",
        '後' to "hou", '天' to "tian", '地' to "di", '人' to "ren", '心' to "xin",
        '爱' to "ai", '愛' to "ai", '情' to "qing", '梦' to "meng", '夢' to "meng",
        '泪' to "lei", '淚' to "lei", '笑' to "xiao", '哭' to "ku", '痛' to "tong",
        '伤' to "shang", '傷' to "shang", '忘' to "wang", '记' to "ji", '記' to "ji",
        '得' to "de", '知' to "zhi", '道' to "dao", '明' to "ming", '白' to "bai",
        '黑' to "hei", '夜' to "ye", '晚' to "wan", '早' to "zao", '日' to "ri",
        '月' to "yue", '星' to "xing", '光' to "guang", '风' to "feng", '風' to "feng",
        '雨' to "yu", '雪' to "xue", '云' to "yun", '雲' to "yun", '花' to "hua",
        '海' to "hai", '水' to "shui", '山' to "shan", '树' to "shu", '火' to "huo",
        '春' to "chun", '夏' to "xia", '秋' to "qiu", '冬' to "dong", '年' to "nian",
        '时' to "shi", '時' to "shi", '间' to "jian", '間' to "jian", '候' to "hou",
        '今' to "jin", '昨' to "zuo", '永' to "yong", '远' to "yuan", '遠' to "yuan",
        '一' to "yi", '二' to "er", '三' to "san", '四' to "si", '五' to "wu",
        '六' to "liu", '七' to "qi", '八' to "ba", '九' to "jiu", '十' to "shi",
        '百' to "bai", '千' to "qian", '万' to "wan", '萬' to "wan", '两' to "liang",
        '兩' to "liang", '半' to "ban", '全' to "quan", '每' to "mei", '多' to "duo",
        '少' to "shao", '大' to "da", '小' to "xiao", '长' to "chang", '長' to "chang",
        '短' to "duan", '高' to "gao", '低' to "di", '深' to "shen", '浅' to "qian",
        '好' to "hao", '坏' to "huai", '美' to "mei", '真' to "zhen", '假' to "jia",
        '新' to "xin", '旧' to "jiu", '冷' to "leng", '暖' to "nuan", '热' to "re",
        '甜' to "tian", '苦' to "ku", '静' to "jing", '靜' to "jing", '慢' to "man",
        '快' to "kuai", '轻' to "qing", '輕' to "qing", '重' to "zhong", '亮' to "liang",
        '暗' to "an", '红' to "hong", '紅' to "hong", '蓝' to "lan", '藍' to "lan",
        '青' to "qing", '绿' to "lv", '黄' to "huang", '金' to "jin", '银' to "yin",
        '手' to "shou", '眼' to "yan", '睛' to "jing", '脸' to "lian", '臉' to "lian",
        '头' to "tou", '頭' to "tou", '发' to "fa", '發' to "fa", '声' to "sheng",
        '聲' to "sheng", '音' to "yin", '歌' to "ge", '词' to "ci", '曲' to "qu",
        '话' to "hua", '話' to "hua", '字' to "zi", '名' to "ming", '影' to "ying",
        '路' to "lu", '街' to "jie", '城' to "cheng", '家' to "jia", '门' to "men",
        '門' to "men", '窗' to "chuang", '灯' to "deng", '燈' to "deng", '伞' to "san",
        '车' to "che", '船' to "chuan", '飞' to "fei", '飛' to "fei", '落' to "luo",
        '开' to "kai", '開' to "kai", '关' to "guan", '關' to "guan", '放' to "fang",
        '拿' to "na", '抱' to "bao", '牵' to "qian", '牽' to "qian", '等' to "deng",
        '找' to "zhao", '留' to "liu", '离' to "li", '離' to "li", '别' to "bie",
        '別' to "bie", '散' to "san", '聚' to "ju", '变' to "bian", '變' to "bian",
        '过' to "guo", '過' to "guo", '错' to "cuo", '錯' to "cuo", '怕' to "pa",
        '敢' to "gan", '愿' to "yuan", '願' to "yuan", '望' to "wang", '信' to "xin",
        '念' to "nian", '思' to "si", '恋' to "lian", '戀' to "lian", '陪' to "pei",
        '伴' to "ban", '守' to "shou", '护' to "hu", '等' to "deng", '待' to "dai",
        '世' to "shi", '界' to "jie", '生' to "sheng", '命' to "ming", '活' to "huo",
        '死' to "si", '老' to "lao", '空' to "kong", '无' to "wu", '無' to "wu",
        '没' to "mei", '沒' to "mei", '别' to "bie", '只' to "zhi", '因' to "yin",
        '所' to "suo", '以' to "yi", '如' to "ru", '果' to "guo", '但' to "dan",
        '却' to "que", '卻' to "que", '可' to "ke", '什' to "shen", '么' to "me",
        '麼' to "me", '怎' to "zen", '谁' to "shei", '誰' to "shei", '哪' to "na",
        '吗' to "ma", '嗎' to "ma", '呢' to "ne", '吧' to "ba", '啊' to "a",
        '呀' to "ya", '哦' to "o", '着' to "zhe", '著' to "zhe", '过' to "guo",
        '孤' to "gu", '独' to "du", '獨' to "du", '寂' to "ji", '寞' to "mo",
        '温' to "wen", '柔' to "rou", '幸' to "xing", '福' to "fu", '快' to "kuai",
        '乐' to "le", '樂' to "le", '悲' to "bei", '欢' to "huan", '喜' to "xi",
        '微' to "wei", '尘' to "chen", '阳' to "yang", '陽' to "yang", '光' to "guang",
        '回' to "hui", '忆' to "yi", '憶' to "yi", '曾' to "ceng", '经' to "jing",
        '經' to "jing", '已' to "yi", '总' to "zong", '總' to "zong", '终' to "zhong",
        '終' to "zhong", '于' to "yu", '於' to "yu", '直' to "zhi", '才' to "cai",
        '像' to "xiang", '样' to "yang", '樣' to "yang", '边' to "bian", '邊' to "bian",
        '身' to "shen", '旁' to "pang", '眼' to "yan", '前' to "qian", '背' to "bei"
    )

    fun hasNonLatinCjk(text: String): Boolean {
        for (ch in text) {
            val c = ch.code
            if (c in 0xAC00..0xD7A3 || c in 0x1100..0x11FF || // Hangul
                c in 0x3040..0x309F || c in 0x30A0..0x30FF || // Hiragana & Katakana
                c in 0x4E00..0x9FFF                           // CJK Unified Ideographs
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Converts Korean Hangul, Japanese Kana/Kanji, and Mandarin Hanzi into clean Latin phonetics.
     * Returns empty string if input has no CJK/Korean script.
     */
    fun romanize(text: String): String {
        if (text.isBlank() || !hasNonLatinCjk(text)) return ""

        val hasKana = text.any { it.code in 0x3040..0x30FF }
        val hasHangul = text.any { it.code in 0xAC00..0xD7A3 }

        val sb = StringBuilder(text.length * 2)
        var i = 0
        var lastWasRom = false
        var doubleNextConsonant = false

        while (i < text.length) {
            val ch = text[i]
            val code = ch.code

            // 1. Korean Hangul algorithmic decomposition (U+AC00..U+D7A3)
            if (code in 0xAC00..0xD7A3) {
                val sIdx = code - 0xAC00
                val l = sIdx / 588
                val v = (sIdx % 588) / 28
                val t = sIdx % 28
                val syl = HANGUL_INITIAL[l] + HANGUL_MEDIAL[v] + HANGUL_FINAL[t]
                if (lastWasRom && sb.isNotEmpty() && sb.last() != ' ' && sb.last() != '-') {
                    sb.append('-')
                }
                sb.append(syl)
                lastWasRom = true
                i++
                continue
            }

            // 2. Japanese Sokuon (っ / ッ) -> double next consonant
            if (ch == 'っ' || ch == 'ッ') {
                doubleNextConsonant = true
                i++
                continue
            }

            // 3. Japanese Chouon (ー) -> lengthen previous vowel
            if (ch == 'ー') {
                if (sb.isNotEmpty()) {
                    val last = sb.last()
                    if (last in "aeiou") sb.append(last)
                }
                i++
                continue
            }

            // 4. Japanese 2-char Kana digraphs
            if (i + 1 < text.length) {
                val pair = text.substring(i, i + 2)
                val dig = KANA_DIGRAPHS[pair]
                if (dig != null) {
                    if (doubleNextConsonant && dig.isNotEmpty()) {
                        sb.append(if (dig.startsWith("ch")) 't' else dig[0])
                        doubleNextConsonant = false
                    }
                    sb.append(dig)
                    lastWasRom = true
                    i += 2
                    continue
                }
            }

            // 5. Japanese single Kana
            val singleKana = KANA_SINGLE[ch]
            if (singleKana != null) {
                if (doubleNextConsonant && singleKana.isNotEmpty()) {
                    sb.append(if (singleKana.startsWith("ch")) 't' else singleKana[0])
                    doubleNextConsonant = false
                }
                sb.append(singleKana)
                lastWasRom = true
                i++
                continue
            }

            // 6. CJK Ideographs (2-char J-Pop compounds, then single Kanji/Pinyin)
            if (code in 0x4E00..0x9FFF) {
                if (hasKana && !hasHangul && i + 1 < text.length) {
                    val comp = JP_COMPOUNDS[text.substring(i, i + 2)]
                    if (comp != null) {
                        if (doubleNextConsonant && comp.isNotEmpty()) {
                            sb.append(comp[0])
                            doubleNextConsonant = false
                        }
                        sb.append(comp)
                        lastWasRom = true
                        i += 2
                        continue
                    }
                }
                val mapped = if (hasKana && !hasHangul) {
                    JP_KANJI[ch] ?: ZH_PINYIN[ch]
                } else {
                    ZH_PINYIN[ch] ?: JP_KANJI[ch]
                }
                if (mapped != null) {
                    if (doubleNextConsonant && mapped.isNotEmpty()) {
                        sb.append(mapped[0])
                        doubleNextConsonant = false
                    }
                    if (!hasKana && sb.isNotEmpty() && sb.last().isLetter()) {
                        sb.append(' ')
                    }
                    sb.append(mapped)
                    if (!hasKana) sb.append(' ')
                    lastWasRom = true
                } else {
                    sb.append(ch)
                    lastWasRom = false
                }
                i++
                continue
            }

            // Pass through punctuation, spaces, and existing Latin characters
            doubleNextConsonant = false
            if (ch == '　') {
                sb.append(' ')
            } else {
                sb.append(ch)
            }
            lastWasRom = false
            i++
        }

        return sb.toString()
            .replace(Regex("\\s{2,}"), " ")
            .replace(" -", " ")
            .replace("- ", " ")
            .trim()
    }
}
