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

/**
 * 275听书网 (https://m.i275.com)
 *
 * 站点特性:
 * - 发现功能: 站点无传统分类, 首页有"最近上架"书单, 即作为发现入口
 * - 章节在书籍详情页一次性全部返回(单页, 大书可达几千章)
 * - 章节播放页的音频地址写在 JS 里, 且要求先建立 PHPSESSID 会话(访问任意页面即可)
 *
 * 音频说明(已实测):
 * - 用**桌面 UA** 抓章节页时, 站点随机下发两类音频源:
 *     a) 喜马拉雅免费试听直链 (audiopay.cos.tx.xmcdn.com/...m4a?sign=...), http/https 均可直接播放;
 *     b) 官方 App 专用地址 (audio.tingshijie.com/...m4a), 第三方一律不可播:
 *        http → 403 "Access Denied: Please use the official App.", https → 证书已过期(忽略证书仍 403)。
 * - 分配按请求随机(实测约各半), 本源多次重试只收取 a) 可播直链, **绝不用 b) 兜底**;
 *   若重试抽不到可播直链则返回空串(交 App/用户重试), 而不是返回注定播不了的地址。
 */
object I275 : TingShu() {

    private const val BASE = "https://m.i275.com"

    override fun getSourceId(): String = "91dcd8b6-ce38-488c-a27d-e42b8040203e"

    override fun getUrl(): String = BASE

    override fun getName(): String = "275听书网"

    override fun getDesc(): String = "275听书网-海量免费有声小说"

    override fun isDiscoverable(): Boolean = true

    override fun isSearchable(): Boolean = true

    override fun search(keywords: String, page: Int): Pair<List<Book>, Int> {
        // 该站搜索无分页, 结果一次性返回
        if (page > 1) return Pair(emptyList(), 1)
        val doc = Jsoup.connect("$BASE/search.php")
            .config(false)
            .data("q", keywords)
            .get()

        val list = ArrayList<Book>()
        doc.select(".bg-white .divide-y > a").forEach { item ->
            var coverUrl = item.selectFirst("img")?.attr("src") ?: ""
            if (coverUrl.startsWith("/")) coverUrl = BASE + coverUrl
            val bookUrl = item.absUrl("href")
            val title = item.selectFirst("h3")?.text()?.trim() ?: ""
            var author = ""
            var artist = ""
            item.select("p.text-xs").forEach { p ->
                when (p.selectFirst("span")?.text()) {
                    "演播" -> artist = p.ownText().trim()
                    "作者" -> author = p.ownText().trim()
                }
            }
            val intro = item.selectFirst("p.line-clamp-2")?.text()?.trim() ?: ""
            list.add(Book(coverUrl, bookUrl, title, author, artist).apply {
                this.intro = intro
                this.sourceId = getSourceId()
            })
        }
        return Pair(list, 1)
    }

    override fun getAudioUrlExtractor(): AudioUrlExtractor {
        // 章节页把音频地址写在 JS 里。用**桌面 UA**抓取时, 站点会随机下发两种来源:
        //   - 喜马拉雅免费试听直链 (audiopay.cos.tx.xmcdn.com/..., http/https 均可直接播放)
        //   - 官方App专用地址 (audio.tingshijie.com/..., 第三方一律不可播:
        //       http → 403 "Access Denied", https → 证书已过期, 忽略证书仍 403)
        // 分配按请求随机, 因此必须多次重试, 且**只收取可播的喜马拉雅直链**;
        // 绝不能用官方App专用源兜底(那是注定播不了的地址)。
        // 若重试多次仍抽不到可播直链, 返回空串, 由 App/用户重试, 而不是塞一个坏 URL。
        // 章节页访问要求已建立 PHPSESSID 会话(访问站点任意页面即可), 这里用首页预热。
        // 重要: Jsoup 每次调用 connect() 创建独立的 Connection, 默认不共享 cookie。
        // 预热拿到的 PHPSESSID 必须手动传递给章节页请求, 否则服务器返回空页面(0字节)。
        AudioUrlCustomExtractor.setUp { chapterUrl ->
            try {
                // 1. 预热: 访问首页建立会话, 用 execute() 捕获 Set-Cookie
                val cookies = try {
                    Jsoup.connect(BASE).config(true).execute().cookies()
                } catch (e: Exception) {
                    emptyMap()
                }
                // 站点把音频地址写在 JS 字符串里, 且对 / 做了 \/ 转义, 例如:
                //   url: "http:\/\/audiopay.cos.tx.xmcdn.com\/download\/...m4a?..."
                // 因此正则的协议部分必须兼容 \/ 转义; 匹配后再把 \/ 还原成 /,
                // 否则下游播放器拿到的是带反斜杠的"伪 URL", 无法播放,
                // 表现为"章节有标题但没有对应音频"。
                val audioRe = Regex("https?:\\\\?/\\\\?/[^\"'\\s<>]+?\\.(?:m4a|mp3)[^\"'\\s<>]*")
                var result = "" // 命中可播喜马拉雅直链
                repeat(10) {
                    if (result.isNotEmpty()) return@repeat
                    val urls = try {
                        // 带上预热 cookies, 否则服务器返回空页面
                        audioRe.findAll(Jsoup.connect(chapterUrl).config(true).cookies(cookies).get().html())
                            .map { it.value }.toList().distinct()
                    } catch (e: Exception) {
                        return@repeat
                    }
                    result = urls.firstOrNull { it.contains("xmcdn") || it.contains("ximalaya") } ?: ""
                }
                // 只返回可播的喜马拉雅直链; 同时解开 JS 字符串里的 \/ 转义,
                // 并把可能下发的 http:// 规范为 https://, 规避 https 上下文里的混合内容拦截。
                if (result.isEmpty()) "" else result.replace("\\/", "/").replace(Regex("^http://"), "https://")
            } catch (e: Exception) {
                ""
            }
        }
        return AudioUrlCustomExtractor
    }

    override fun getCategoryMenus(): List<CategoryMenu> {
        // 站点无传统分类, 首页提供"最近上架"书单, 作为唯一发现入口
        return listOf(CategoryMenu("发现", listOf(CategoryTab("最近上架", "$BASE/"))))
    }

    override fun getCategoryList(url: String): Category {
        // 首页"最近上架"区块, 单页 12 本, 无分页
        val list = try {
            val doc = Jsoup.connect(BASE).config(false).get()
            parseHomeBooks(doc)
        } catch (e: Exception) {
            emptyList()
        }
        return Category(list, 1, 1, url, "")
    }

    override fun getBookDetailInfo(bookUrl: String, loadEpisodes: Boolean, loadFullPages: Boolean): BookDetail {
        val doc = Jsoup.connect(bookUrl).config(false).get()
        val coverUrl = doc.selectFirst("div.bg-white.p-4 img")?.attr("src") ?: ""
        val title = doc.selectFirst("h1.text-2xl")?.text()?.trim() ?: ""
        val author = doc.selectFirst("p:contains(作者：) span")?.text()?.trim() ?: ""
        val artist = doc.selectFirst("p:contains(演播：) span")?.text()?.trim() ?: ""
        val intro = doc.selectFirst("p.line-clamp-3")?.text()?.trim() ?: ""

        val episodes = ArrayList<Episode>()
        if (loadEpisodes) {
            doc.select("div.grid a[id^=\"chapter-pos-\"]").forEach { it ->
                val name = it.select("span.text-sm").text().trim()
                val url = it.absUrl("href")
                if (name.isNotEmpty() && url.isNotEmpty()) {
                    episodes.add(Episode(name, url))
                }
            }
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

    /**
     * 解析首页"最近上架"区块的书本卡片。
     * 卡片结构: a[href^=/book/] > img + div.font-medium.text-sm(标题) + div.text-xs(XX 演播)
     */
    private fun parseHomeBooks(doc: org.jsoup.nodes.Document): List<Book> {
        val list = ArrayList<Book>()
        doc.select("a[href^=\"/book/\"]").forEach { item ->
            var coverUrl = item.selectFirst("img")?.attr("src") ?: ""
            if (coverUrl.startsWith("/")) coverUrl = BASE + coverUrl
            val bookUrl = item.absUrl("href")
            val title = item.selectFirst("div.font-medium.text-sm")?.text()?.trim() ?: ""
            var artist = item.selectFirst("div.text-xs.text-gray-500")?.text()?.trim().orEmpty()
            // 形如 "一木Mr_仓央剧社 演播"
            artist = artist.removeSuffix("演播").trim()
            if (title.isNotEmpty() && bookUrl.isNotEmpty()) {
                list.add(Book(coverUrl, bookUrl, title, "", artist).apply {
                    this.sourceId = getSourceId()
                })
            }
        }
        return list
    }
}