package com.kidguard.app

import android.content.Context
import kidguard.core.DomainAllowlist

/** 앱별 허용 사이트 바꾸기 (문자 명령과 화면 공통). */
object SiteEdits {
    fun allowForApp(context: Context, domain: String, pkg: String): String {
        val store = Store.get(context)
        val rules = store.siteRules()
        val list = DomainAllowlist(rules.forApp(pkg).all).apply { add(domain) }
        store.saveAppSites(rules.withApp(pkg, list))
        return "OK\n" + appsText(context, pkg)
    }

    fun denyForApp(context: Context, domain: String, pkg: String): String {
        val store = Store.get(context)
        val rules = store.siteRules()
        val list = DomainAllowlist(rules.forApp(pkg).all).apply { remove(domain) }
        store.saveAppSites(rules.withApp(pkg, list))
        return "OK\n" + appsText(context, pkg)
    }

    /** 앱별 목록 글 ("패키지=도메인,…" 줄, 자기 목록만이면 "!="). [pkg] 가 있으면 그 앱만. */
    fun appsText(context: Context, pkg: String?): String {
        val rules = Store.get(context).siteRules()
        val r = if (pkg == null) rules else kidguard.core.SiteRules(rules.common, rules.perApp.filterKeys { it == pkg }, rules.ownOnly.filter { it == pkg }.toSet())
        return r.appsText().ifEmpty { if (pkg == null) "앱별 허용 없음" else "$pkg: 앱별 허용 없음" }
    }
}
