package com.github.eprendre.sources_by_talon

import com.github.eprendre.tingshu.sources.TingShu

object SourceEntry {

    /**
     * 说明
     */
    @JvmStatic
    fun getDesc(): String {
        return "Talon的书源"
    }

    /**
     * 内容分类标识(听书/视频/音乐)。
     */
    @JvmStatic
    fun getCategory(): String {
        return "听书"
    }

    /**
     * 返回此包下面的源。
     */
    @JvmStatic
    fun getSources(): List<TingShu> {
        return listOf(I275, Youtingwang, Tingshuwang)
    }
}