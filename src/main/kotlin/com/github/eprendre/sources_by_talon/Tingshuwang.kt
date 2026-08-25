package com.github.eprendre.sources_by_talon

import com.github.eprendre.tingshu.extensions.config
import com.github.eprendre.tingshu.sources.AudioUrlCustomExtractor
import com.github.eprendre.tingshu.sources.AudioUrlExtractor
import com.github.eprendre.tingshu.sources.TingShu
import com.github.eprendre.tingshu.utils.Book
import com.github.eprendre.tingshu.utils.BookDetail
import com.github.eprendre.tingshu.utils.Category
import com.github.eprendre.tingshu.utils.CategoryMenu
import com.github.eprendre.tingshu.utils.CategoryTab
import com.github.eprendre.tingshu.utils.Episode
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * 听书网 (https://www.tingshuwang.cc)
 *
 * 站点特性(已实测):
 * - 分类为玄幻武侠/都市言情等, 分类页与搜索页均为 `div.book` 卡片结构
 * - 书籍详情页一次性返回全部章节(单页, 大书可达上千章), `div.book-chpater-list` 容器
 * - 章节播放页的音频地址写在内联 script 的 `videourl:'...'` 变量里, 同站直链,
 *   无防盗链, 直接正则可提取(200/audio/x-m4a)
 */
object Tingshuwang : TingShu() {

    private const val BASE = "https://www.tingshuwang.cc"

    override fun getSourceId(): String = "19c20092-702d-4692-9c79-e2a112ca78af"

    override fun getUrl(): String = BASE

    override fun getName(): String = "听书网"

    override fun getDesc(): String = "听书网-有声小说"

    override fun isDiscoverable(): Boolean = true

    override fun isSearchable(): Boolean = true

    override fun isWebViewNotRequired(): Boolean = true

    override fun search(keywords: String, page: Int): Pair<List<Book>, Int> {
        if (page > 1) return Pair(emptyList(), 1)
        val doc = try {
            Jsoup.connect("$BASE/so/${java.net.URLEncoder.encode(keywords, "UTF-8")}/")
                .config(false).get()
        } catch (e: Exception) {
            return Pair(emptyList(), 1)
        }
        return Pair(parseBookList(doc), 1)
    }

    override fun getAudioUrlExtractor(): AudioUrlExtractor {
        AudioUrlCustomExtractor.setUp { chapterUrl ->
            try {
                val html = Jsoup.connect(chapterUrl).config(false).get().html()
                // 优先取 videourl 变量
                val vd = Regex("['\"]videourl['\"]?\\s*[:=]\\s*['\"]([^'\"]+)['\"]").find(html)?.groupValues?.get(1)
                if (!vd.isNullOrEmpty() && vd.startsWith("http")) return@setUp vd
                if (!vd.isNullOrEmpty()) return@setUp BASE + vd
                // 兜底: 直接找页面内的 mp3/m4a 直链
                val m = Regex("https?://[^\\s\"'<>]+\\.(?:mp3|m4a)[^\\s\"'<>]*").find(html)?.value
                    ?: Regex("/[^\\s\"'<>]+\\.(?:mp3|m4a)[^\\s\"'<>]*").find(html)?.value
                m?.let { if (it.startsWith("http")) return@setUp it else return@setUp BASE + it }
                ""
            } catch (e: Exception) {
                ""
            }
        }
        return AudioUrlCustomExtractor
    }

    override fun getCategoryMenus(): List<CategoryMenu> {
        // 首页导航分类
        return listOf(
            CategoryMenu("分类", listOf(
                CategoryTab("玄幻武侠", "$BASE/book/xuanhuanwuxia/"),
                CategoryTab("都市言情", "$BASE/book/dushiyanqing/"),
                CategoryTab("恐怖悬疑", "$BASE/book/kongbuxuanyi/"),
                CategoryTab("综艺娱乐", "$BASE/book/zongyiyule/"),
                CategoryTab("网游竞技", "$BASE/book/wangyoujingji/"),
                CategoryTab("军事历史", "$BASE/book/junshilishi/"),
                CategoryTab("刑侦推理", "$BASE/book/tuilixiaoshuo/"),
                CategoryTab("职场商战", "$BASE/book/zhichangshangzhan/"),
                CategoryTab("完结小说", "$BASE/book/wanjie/"),
                CategoryTab("连载小说", "$BASE/book/lianzai/")
            ))
        )
    }

    override fun getCategoryList(url: String): Category {
        // 分类页与搜索页同结构; 先取第一页
        return try {
            val list = parseBookList(Jsoup.connect(url).config(false).get())
            Category(list, 1, 1, url, "")
        } catch (e: Exception) {
            Category(emptyList(), 1, 1, url, "")
        }
    }

    override fun getBookDetailInfo(bookUrl: String, loadEpisodes: Boolean, loadFullPages: Boolean): BookDetail {
        val doc = Jsoup.connect(bookUrl).config(false).get()
        // 书籍信息区
        var coverUrl = doc.select("div.book-img img").firstOrNull()?.attr("src") ?: ""
        if (coverUrl.startsWith("/")) coverUrl = BASE + coverUrl
        val title = doc.selectFirst("h1")?.text()?.trim() ?: ""
        var author = cleanup(doc.selectFirst("dd.author")?.text().orEmpty(), "作者")
        var artist = cleanup(doc.selectFirst("dd.anchor")?.text().orEmpty(), "主播")
        val intro = doc.selectFirst("dd.intro p")?.text()?.trim().orEmpty()

        val episodes = ArrayList<Episode>()
        if (loadEpisodes) {
            val chapterList = doc.selectFirst("div.book-chpater-list") ?: return BookDetail(
                episodes, intro, artist, author, 0, coverUrl
            )
            val epRe = Regex("第(\\d+)")
            val tmp = ArrayList<Pair<Int, Episode>>()
            chapterList.select("a[href]").forEach { a ->
                val name = a.text().trim()
                val url = a.absUrl("href")
                if (name.isEmpty() || url.isEmpty()) return@forEach
                val no = epRe.find(name)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("^(\\d+)").find(name)?.groupValues?.get(1)?.toIntOrNull()
                    ?: return@forEach
                tmp.add(no to Episode(name, url))
            }
            tmp.sortedBy { it.first }.forEach { episodes.add(it.second) }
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

    /** 去掉 dd xxx 文本里的"作者："/"主播："前缀 */
    private fun cleanup(raw: String, prefix: String): String {
        var s = raw.removePrefix("$prefix：").removePrefix(prefix).trim()
        // 纯文本可能还有内联 (作者：xxx 主播：yyy 挤在同一段), 取第一个子段
        s = s.split("作者", "主播").first().trim()
        return s
    }

    /** 解析书籍卡片列表(搜索页/分类页复用): div.book */
    private fun parseBookList(doc: Document): List<Book> {
        val list = ArrayList<Book>()
        doc.select("div.book").forEach { item ->
            val info = item.selectFirst("div.book-info") ?: return@forEach
            val a = info.selectFirst("dt h5 a") ?: return@forEach
            var coverUrl = item.selectFirst("div.book-img img")?.attr("src") ?: ""
            if (coverUrl.startsWith("/")) coverUrl = BASE + coverUrl
            val bookUrl = a.absUrl("href")
            val title = a.text().trim()
            val author = cleanup(info.selectFirst("dd.author")?.text().orEmpty(), "作者")
            val artist = cleanup(info.selectFirst("dd.anchor")?.text().orEmpty(), "主播")
            val intro = info.selectFirst("dd.intro p")?.text()?.trim().orEmpty()
            if (title.isNotEmpty() && bookUrl.isNotEmpty()) {
                list.add(Book(coverUrl, bookUrl, title, author, artist).apply {
                    this.intro = intro
                    this.sourceId = getSourceId()
                })
            }
        }
        return list
    }
}