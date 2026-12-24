package pl.sinusoide.sinuschat.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.window.embedding.ActivityFilter
import androidx.window.embedding.ActivityRule
import androidx.window.embedding.EmbeddingRule
import androidx.window.embedding.RuleController
import androidx.window.embedding.SplitAttributes
import androidx.window.embedding.SplitController
import androidx.window.embedding.SplitPairFilter
import androidx.window.embedding.SplitPairRule
import androidx.window.embedding.SplitPlaceholderRule
import androidx.window.embedding.SplitRule
import pl.sinusoide.sinuschat.EmptyPaneActivity
import pl.sinusoide.sinuschat.MainActivity

object TwoPane {

    private const val MIN_WIDTH_DP = 840
    private const val MIN_SMALLEST_DP = 480
    private const val LIST_RATIO = 0.36f

    private val panes = listOf(
        "messenger.ChatActivity", "bt.BtChatActivity", "messenger.NewChatActivity",
        "messenger.ContactProfileActivity", "messenger.GroupProfileActivity", "messenger.ForwardActivity",
        "messenger.AddHubActivity", "messenger.GroupCreatorActivity", "messenger.AddGroupMembersActivity",
        "messenger.MediaGalleryActivity", "messenger.SafetyNumberActivity", "messenger.DisappearingSettingsActivity",
        "messenger.MuteSettingsActivity", "NotificationSettingsActivity", "ScreenLockSettingsActivity",
        "BackupActivity", "TransferSendActivity", "RecoveryKeyActivity", "SiniaFileActivity",
        "pclink.ProximitySetupActivity", "pclink.PcLinkActivity", "BlockedActivity", "PrivacySettingsActivity",
        "ThemeSettingsActivity", "LanguageActivity", "AccountSettingsActivity", "ChangeEmailActivity",
        "DeleteAccountActivity", "InternetSettingsActivity", "tor.TorRouteActivity", "AiModelsActivity",
        "TranslationSettingsActivity", "StorageSettingsActivity", "LargeFilesActivity", "SupportActivity",
        "DocumentsActivity", "ExperimentalActivity", "SoundSettingsActivity", "DiagnosticsActivity",
        "ReportProblemActivity", "bt.BtSetupActivity", "backup.ExternalExportActivity",
        "backup.ExternalImportActivity", "EmailToKeyActivity", "DesktopPaneActivity",
    )

    private val fullWindow = listOf(
        "DesktopFullActivity",
        "ScreenLockActivity", "setup.SetupActivity", "util.CropActivity", "decoy.DecoyChatsActivity",
        "messenger.MultimediaActivity", "call.CallActivity", "call.GroupCallActivity",
        "call.WalkieTalkieActivity", "call.IncomingCallActivity", "TermsUpdateActivity", "KeyUpgradeActivity",
        "UpdateActivity", "util.RestartActivity", "messenger.QrLinkActivity", "messenger.QrScanActivity",
        "messenger.ViewOnceActivity", "SessionKickedActivity", "tor.TorStartupActivity", "StorageBlockedActivity",
    )

    interface RootPane

    private const val DESKTOP_LIST_DP = 340f

    fun install(ctx: Context) {
        runCatching {
            val app = ctx.applicationContext
            RuleController.getInstance(app).setRules(rules(app))
            val split = SplitController.getInstance(app)
            if (split.splitSupportStatus == SplitController.SplitSupportStatus.SPLIT_AVAILABLE) {
                split.setSplitAttributesCalculator { params ->
                    if (!params.areDefaultConstraintsSatisfied) return@setSplitAttributesCalculator SplitAttributes.Builder()
                        .setSplitType(SplitAttributes.SplitType.SPLIT_TYPE_EXPAND)
                        .build()
                    if (!DesktopMode.enabled) return@setSplitAttributesCalculator params.defaultSplitAttributes
                    val density = params.parentWindowMetrics.density
                    val width = params.parentWindowMetrics.bounds.width().toFloat()
                    val ratio = if (width <= 0f) LIST_RATIO else (DESKTOP_LIST_DP * density / width).coerceIn(0.2f, 0.5f)
                    SplitAttributes.Builder()
                        .setSplitType(SplitAttributes.SplitType.ratio(ratio))
                        .setLayoutDirection(SplitAttributes.LayoutDirection.LOCALE)
                        .build()
                }
            }
        }
    }

    fun refresh(ctx: Context) {
        runCatching { androidx.window.embedding.ActivityEmbeddingController.getInstance(ctx.applicationContext).invalidateVisibleActivityStacks() }
    }

    fun isRoot(a: Activity): Boolean = a.isTaskRoot || a is RootPane

    fun isList(a: Activity): Boolean = a is MainActivity && runCatching {
        androidx.window.embedding.ActivityEmbeddingController.getInstance(a).isActivityEmbedded(a)
    }.getOrDefault(false)

    private fun component(ctx: Context, name: String) =
        ComponentName(ctx.packageName, "pl.sinusoide.sinuschat.$name")

    private fun rules(ctx: Context): Set<EmbeddingRule> {
        val main = ComponentName(ctx, MainActivity::class.java)
        val attrs = SplitAttributes.Builder()
            .setSplitType(SplitAttributes.SplitType.ratio(LIST_RATIO))
            .setLayoutDirection(SplitAttributes.LayoutDirection.LOCALE)
            .build()
        val pair = SplitPairRule.Builder(panes.map { SplitPairFilter(main, component(ctx, it), null) }.toSet())
            .setDefaultSplitAttributes(attrs)
            .setMinWidthDp(MIN_WIDTH_DP)
            .setMinSmallestWidthDp(MIN_SMALLEST_DP)
            .setFinishPrimaryWithSecondary(SplitRule.FinishBehavior.NEVER)
            .setFinishSecondaryWithPrimary(SplitRule.FinishBehavior.ALWAYS)
            .setClearTop(true)
            .build()
        val placeholder = SplitPlaceholderRule.Builder(
            setOf(ActivityFilter(main, null)),
            Intent().setComponent(ComponentName(ctx, EmptyPaneActivity::class.java)),
        )
            .setDefaultSplitAttributes(attrs)
            .setMinWidthDp(MIN_WIDTH_DP)
            .setMinSmallestWidthDp(MIN_SMALLEST_DP)
            .setFinishPrimaryWithPlaceholder(SplitRule.FinishBehavior.ADJACENT)
            .setSticky(false)
            .build()
        val expand = ActivityRule.Builder(fullWindow.map { ActivityFilter(component(ctx, it), null) }.toSet())
            .setAlwaysExpand(true)
            .build()
        return setOf(pair, placeholder, expand)
    }
}
