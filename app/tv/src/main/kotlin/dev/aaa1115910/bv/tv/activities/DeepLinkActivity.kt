package dev.aaa1115910.bv.tv.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dev.aaa1115910.bv.repository.UserRepository
import dev.aaa1115910.bv.tv.activities.video.SeasonInfoActivity
import dev.aaa1115910.bv.tv.activities.video.VideoInfoActivity
import dev.aaa1115910.bv.tv.deeplink.BilibiliDeepLinkParser
import dev.aaa1115910.bv.tv.deeplink.BilibiliDeepLinkTarget
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject

/**
 * Handles external `ACTION_VIEW` deep links (e.g. Android TV Remote v2 AppLink casting)
 * for Bilibili videos, bangumi seasons/episodes, and `b23.tv` short links.
 */
class DeepLinkActivity : ComponentActivity() {
    private val userRepository: UserRepository by inject()
    private val logger = KotlinLogging.logger {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val rawUrl = intent?.dataString?.trim()
        if (rawUrl.isNullOrEmpty()) {
            finish()
            return
        }

        lifecycleScope.launch {
            val isLocked = withContext(Dispatchers.Default) {
                userRepository.findUserByUid(userRepository.uid)?.lock?.isNotBlank() == true
            }
            if (isLocked) {
                startActivity(Intent(this@DeepLinkActivity, MainActivity::class.java))
                finish()
                return@launch
            }

            var target = BilibiliDeepLinkParser.parse(rawUrl)
            if (target is BilibiliDeepLinkTarget.ShortLink) {
                val shortUrl = target.url
                val expanded = withContext(Dispatchers.IO) {
                    BilibiliDeepLinkParser.resolveShortLink(shortUrl)
                }
                logger.info { "Expanded short link $shortUrl -> $expanded" }
                target = expanded?.let { BilibiliDeepLinkParser.parse(it) }
            }

            when (val resolved = target) {
                is BilibiliDeepLinkTarget.Video -> {
                    logger.info {
                        "Opening video deep link aid=${resolved.aid}, part=${resolved.partIndex}, startSec=${resolved.startTimeSec}"
                    }
                    VideoInfoActivity.actionStart(
                        context = this@DeepLinkActivity,
                        aid = resolved.aid,
                        autoPlay = true,
                        partIndex = resolved.partIndex,
                        startTimeSec = resolved.startTimeSec,
                    )
                }
                is BilibiliDeepLinkTarget.Season -> {
                    logger.info { "Opening season deep link epId=${resolved.epId}, seasonId=${resolved.seasonId}" }
                    SeasonInfoActivity.actionStart(
                        this@DeepLinkActivity,
                        epId = resolved.epId,
                        seasonId = resolved.seasonId
                    )
                }
                is BilibiliDeepLinkTarget.LiveRoom -> {
                    logger.info { "Handing off live room link to system handler: ${resolved.url}" }
                    val handoff = Intent(Intent.ACTION_VIEW, Uri.parse(resolved.url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { startActivity(handoff) }.onFailure {
                        Toast.makeText(this@DeepLinkActivity, "No live app available for this link", Toast.LENGTH_SHORT).show()
                    }
                }
                is BilibiliDeepLinkTarget.ShortLink, null -> {
                    logger.warn { "Unsupported Bilibili deep link: $rawUrl" }
                    Toast.makeText(this@DeepLinkActivity, "Unsupported Bilibili link", Toast.LENGTH_SHORT).show()
                    if (isTaskRoot) {
                        startActivity(Intent(this@DeepLinkActivity, MainActivity::class.java))
                    }
                }
            }

            finish()
        }
    }
}
