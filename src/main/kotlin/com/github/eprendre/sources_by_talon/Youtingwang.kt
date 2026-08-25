package com.github.eprendre.sources_by_talon

import com.github.eprendre.tingshu.extensions.config
import com.github.eprendre.tingshu.sources.AudioUrlCustomExtractor
import com.github.eprendre.tingshu.sources.AudioUrlExtractor
import com.github.eprendre.tingshu.sources.CoverUrlExtraHeaders
import com.github.eprendre.tingshu.sources.TingShu
import com.github.eprendre.tingshu.utils.Book
import com.github.eprendre.tingshu.utils.BookDetail
import com.github.eprendre.tingshu.utils.Category
import com.github.eprendre.tingshu.utils.CategoryMenu
import com.github.eprendre.tingshu.utils.CategoryTab
import com.github.eprendre.tingshu.utils.Episode
import com.google.gson.JsonParser
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.TreeMap
import java.net.URLEncoder

/**
 * 有听网 (https://m.ting15.com)
 *
 * 手机端"有听网"(m.ting15.com) 与 PC端"念音网"(www.nianyin.com) 是同一听书站。
 * 本源使用手机域名 m.ting15.com, 其站名为"有听网", 保证 getUrl() 与 getName() 一致。
 *
 * 站点特性(已实测):
 * - 书库均为正版热门有声小说(斗破苍穹/凡人修仙传/剑来/蛊真人等), 每书通常多个演播版本
 * - 搜索/分类/首页的书目卡结构统一: div.clist|tlist|nlist|mlist 下的 `a > dl > dt img + dd h3/p`
 * - 书籍详情页一次返回全部章节(单页, 大书数千集, 无分页), 章节链接形如 /分类/书id/0-序号.html
 * - 章节播放页用 `meta` 标签(_b/_cp/_p/_c)标记 bookId/page/播放参数(注: 无 _l, 传空即可),
 *   音频地址不直接写在页面里, 需 POST `?s=api-getneoplay`(带 xt/l 头)换取 JSON 中的 url/ourl
 * - 音频托管在第三方 CDN(oss-links.guoguo.org.cn), 无防盗链可直接下载,
 *   但 URL 可能含中文与零宽空格(\u200b), 返回前需百分号编码并去掉零宽空格
 */
object Youtingwang : TingShu(), CoverUrlExtraHeaders {

    private const val BASE = "https://m.ting15.com"

    // 列表卡的书本详情链接: /分类/数字.html
    private val bookCardRe = Regex("^$BASE/[^/]+/\\d+\\.html$")
    // 章节播放链接: /分类/书id/页码-序号.html  (序号即第N集)
    private val chapterRe = Regex("^$BASE/[^/]+/\\d+/(\\d+)-(\\d+)\\.html$")

    override fun getSourceId(): String = "3b1917df-50d6-45fe-9129-002babc82847"

    override fun getUrl(): String = BASE

    override fun getName(): String = "有听网"

    override fun getDesc(): String = "有听网-正版热门有声小说"

    override fun isDiscoverable(): Boolean = true

    override fun isSearchable(): Boolean = true

    override fun isWebViewNotRequired(): Boolean = true

    override fun search(keywords: String, page: Int): Pair<List<Book>, Int> {
        // 搜索结果一次性返回, 无分页
        if (page > 1) return Pair(emptyList(), 1)
        val doc = try {
            Jsoup.connect("$BASE/?s=ting-search-wd-${URLEncoder.encode(keywords, "UTF-8")}.html")
                .config(false).get()
        } catch (e: Exception) {
            return Pair(emptyList(), 1)
        }
        return Pair(parseBookList(doc), 1)
    }

    override fun getAudioUrlExtractor(): AudioUrlExtractor {
        AudioUrlCustomExtractor.setUp { chapterUrl ->
            try {
                val doc = Jsoup.connect(chapterUrl).config(false).get()
                val bookId = meta(doc, "_b").ifEmpty { return@setUp "" }
                val page = meta(doc, "_cp").ifEmpty { return@setUp "" }
                val isPay = meta(doc, "_p").ifEmpty { "0" }
                val xt = meta(doc, "_c")
                val lv = meta(doc, "_l") // 该站章节页无 _l, 传空即可
                val resp = Jsoup.connect("$BASE/?s=api-getneoplay")
                    .config(false)
                    .header("xt", xt)
                    .header("l", lv)
                    .header("Referer", "$BASE/")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .data("bookId", bookId)
                    .data("isPay", isPay)
                    .data("page", page)
                    .ignoreContentType(true)
                    .execute()
                val body = resp.body().trimStart('\uFEFF')
                val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
                val aUrl = root?.let {
                    it.get("ourl")?.takeIf { j -> !j.isJsonNull }?.asString.ifNullOrEmpty {
                        it.get("url")?.takeIf { j -> !j.isJsonNull }?.asString ?: ""
                    }
                } ?: ""
                // 去掉零宽空格并百分号编码非 ASCII(中文文件名), 保证播放器/下载能正常打开
                fixAudioUrl(aUrl)
            } catch (e: Exception) {
                ""
            }
        }
        return AudioUrlCustomExtractor
    }

    override fun coverHeaders(coverUrl: String, headers: MutableMap<String, String>): Boolean {
        // 封面图托管在 img-book-oss.guoguo.org.cn, 有防盗链: 不带 Referer 会 404。
        // 注入源站 Referer 后即可正常加载。
        return if (coverUrl.contains("guoguo.org.cn")) {
            headers["Referer"] = "$BASE/"
            true
        } else {
            false
        }
    }

    override fun getCategoryMenus(): List<CategoryMenu> {
        // 首页既作"热门&最新"默认发现入口, 也承载导航分类
        return listOf(
            CategoryMenu("发现", listOf(
                CategoryTab("热门&最新", "$BASE/"),
                CategoryTab("武侠玄幻", "$BASE/wuxiaxuanhuan/"),
                CategoryTab("恐怖灵异", "$BASE/kongbulingyi/"),
                CategoryTab("推理悬疑", "$BASE/tuilixuanyi/"),
                CategoryTab("都市言情", "$BASE/dushiyanqing/"),
                CategoryTab("家庭伦理", "$BASE/jiatinglunli/"),
                CategoryTab("官场职场", "$BASE/wenxuemingzhu/"),
                CategoryTab("经典评书", "$BASE/jingdianpingshu/"),
                CategoryTab("曲艺戏曲", "$BASE/quyixiqu/")
            ))
        )
    }

    override fun getCategoryList(url: String): Category {
        // 首页/分类页卡片结构统一(clist/tlist/nlist/mlist), 同一解析; 先取第一页, 暂不分页
        return try {
            val list = parseBookList(Jsoup.connect(url).config(false).get())
            Category(list, 1, 1, url, "")
        } catch (e: Exception) {
            Category(emptyList(), 1, 1, url, "")
        }
    }

    override fun getBookDetailInfo(bookUrl: String, loadEpisodes: Boolean, loadFullPages: Boolean): BookDetail {
        val doc = Jsoup.connect(bookUrl).config(false).get()
        var coverUrl = doc.selectFirst("section.bookinfo .bimg img")?.attr("src")
            ?: doc.selectFirst("div.book .bimg img")?.attr("src") ?: ""
        if (coverUrl.startsWith("//")) coverUrl = "https:" + coverUrl
        else if (coverUrl.startsWith("/")) coverUrl = BASE + coverUrl
        val title = doc.selectFirst("section.bookinfo .binfo h1, div.book .binfo h1")?.text()?.trim() ?: ""
        val intro = doc.selectFirst("meta[name=description]")?.attr("content")?.trim() ?: ""
        var author = ""
        var artist = ""
        doc.select("section.bookinfo .binfo p, div.book .binfo p").forEach { p ->
            val t = p.ownText().trim()
            when {
                t.startsWith("作者") && author.isEmpty() -> author = t.removePrefix("作者").removePrefix("：").trim()
                t.startsWith("播音") && artist.isEmpty() -> artist = t.removePrefix("播音").removePrefix("：").trim()
            }
        }

        val episodes = ArrayList<Episode>()
        if (loadEpisodes) {
            // 章节名为纯数字, 用 URL 里的序号拼回"第N集"便于展示与排序
            val sorted = TreeMap<Int, Episode>()
            doc.select("a[href]").forEach { a ->
                val url = a.absUrl("href")
                val m = chapterRe.find(url)
                val no = m?.groupValues?.get(2)?.toIntOrNull() ?: return@forEach
                sorted[no] = Episode("第${no}集", url)
            }
            sorted.values.forEach { episodes.add(it) }
        }
        return BookDetail(
            playList = episodes,
            intro = intro,
            artist = artist,
            author = author,
            episodesCount = episodes.size,
            coverUrl = coverUrl
        )
    }

    /** 从 meta 标签读属性值 */
    private fun meta(doc: Document, name: String): String {
        return doc.selectFirst("meta[name=$name]")?.attr("content")?.trim() ?: ""
    }

    /**
     * 统一解析书目卡片(搜索/分类/首页复用)。
     * 卡片结构: div.clist|tlist|nlist|mlist 下 `a[href] > dl > dt img + dd h3/p`,
     * 同一本书可能在多处出现, 按 bookUrl 去重并在多个条目里取带封面者。
     */
    private fun parseBookList(doc: Document): List<Book> {
        val map = LinkedHashMap<String, Book>()
        doc.select("div.clist a[href], div.tlist a[href], div.nlist a[href], div.mlist a[href]").forEach { a ->
            val bookUrl = a.absUrl("href")
            if (!bookUrl.matches(bookCardRe)) return@forEach
            var cover = a.selectFirst("img")?.attr("src") ?: ""
            when {
                cover.startsWith("//") -> cover = "https:" + cover
                cover.startsWith("/") -> cover = BASE + cover
            }
            val title = a.selectFirst("h3")?.text()?.trim() ?: ""
            if (title.isEmpty()) return@forEach
            var author = ""
            var artist = ""
            var intro = ""
            a.select("p").forEach { p ->
                val t = p.ownText().trim()
                when {
                    t.startsWith("作者") -> author = t.removePrefix("作者").removePrefix("：").trim()
                    t.startsWith("播音") -> artist = t.removePrefix("播音").removePrefix("：").trim()
                    p.hasClass("desc") -> intro = p.text().trim()
                }
            }
            val newBook = Book(cover, bookUrl, title, author, artist).apply {
                this.intro = intro
                this.sourceId = getSourceId()
            }
            val exist = map[bookUrl]
            if (exist == null) {
                map[bookUrl] = newBook
            } else if (exist.coverUrl.isNullOrEmpty() && cover.isNotEmpty()) {
                // 后续条目若带封面则用其替换, 保证封面尽量齐全
                map[bookUrl] = newBook
            }
        }
        return ArrayList(map.values)
    }

    /** 去掉零宽空格, 并把 URL 中非 ASCII 字符百分号编码(保留 / : ? & = . % 等 ASCII 标点) */
    private fun fixAudioUrl(url: String): String {
        if (url.isEmpty()) return ""
        val cleaned = url.replace("\u200B", "")
        val sb = StringBuilder()
        for (b in cleaned.toByteArray(Charsets.UTF_8)) {
            val u = b.toInt() and 0xFF
            if (u < 0x20 || u >= 0x7F) {
                sb.append('%').append(String.format("%02X", u))
            } else {
                sb.append(b.toChar())
            }
        }
        return sb.toString()
    }
}

private fun String?.ifNullOrEmpty(default: () -> String): String =
    if (isNullOrEmpty()) default() else this