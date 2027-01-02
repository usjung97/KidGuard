package com.kidguard.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log

/**
 * 유심·번호가 바뀌었는지 본다 (부팅, 통신사 설정이 바뀔 때, 매일 보고 때).
 * 바뀌었으면 보호자에게 인터넷과 문자(확인 꼬리표 붙임)로 알린다. 보호자 앱은 꼬리표로 새 번호의 문자도 알아보고
 * "새 번호로 바꾸기"를 권한다. 번호 읽기 권한(READ_PHONE_STATE, READ_PHONE_NUMBERS)은 보호 시작 때 관리 권한으로 준다.
 */
object SimWatch {
    private fun granted(context: Context, p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** 유심이 들어 있고 쓸 수 있는지 (권한 필요 없음). */
    fun hasSim(context: Context): Boolean = runCatching {
        context.getSystemService(TelephonyManager::class.java).simState == TelephonyManager.SIM_STATE_READY
    }.getOrDefault(true)

    /** 이 폰의 번호. 읽을 수 없으면 null (권한 없음, 유심이 번호를 알려 주지 않음). */
    @SuppressLint("MissingPermission", "HardwareIds")
    fun ownNumber(context: Context): String? = runCatching {
        if (!granted(context, android.Manifest.permission.READ_PHONE_NUMBERS) && !granted(context, android.Manifest.permission.READ_PHONE_STATE)) return null
        val n = if (Build.VERSION.SDK_INT >= 33) {
            val sm = context.getSystemService(SubscriptionManager::class.java)
            sm.getPhoneNumber(SubscriptionManager.getDefaultSmsSubscriptionId())
        } else @Suppress("DEPRECATION") context.getSystemService(TelephonyManager::class.java).line1Number
        n?.takeIf { kidguard.core.PhoneNumbers.normalize(it).length >= 9 }
    }.getOrNull()

    /** 유심 구분 값: 구독 id(새 유심마다 바뀜)와 번호. */
    @SuppressLint("MissingPermission")
    private fun simKey(context: Context): String? = runCatching {
        if (!granted(context, android.Manifest.permission.READ_PHONE_STATE)) return null
        val subs = context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty()
        if (subs.isEmpty()) return null // 유심이 빠져 있을 때는 판단하지 않는다
        subs.map { it.subscriptionId }.sorted().joinToString(",") + "|" + kidguard.core.PhoneNumbers.normalize(ownNumber(context).orEmpty())
    }.getOrNull()

    fun check(context: Context) {
        val store = Store.get(context)
        val key = simKey(context) ?: return
        val old = store.simKey
        store.simKey = key
        if (old.isEmpty() || old == key || !store.isConfigured) return
        val number = ownNumber(context)
        val text = "[KidGuard] 알림: 자녀 폰 유심/번호가 바뀌었습니다" + (number?.let { " (새 번호: ${kidguard.core.PhoneNumbers.format(it)})" } ?: "") +
            ". 보호자 앱에서 자녀 폰 번호를 새 번호로 바꿔 주세요"
        Log.i("KidGuard", "sim changed: $old -> $key")
        Thread {
            Remote.pushToParent(context, text)
            store.parentNumbers.forEach { StatusReport.send(context, it, text, forceTag = true) }
        }.start()
    }

    /** 통신사 설정이 바뀔 때(유심 교체 포함) 다시 본다. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { check(context) }
    }
}
