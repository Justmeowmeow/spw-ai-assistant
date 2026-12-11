package com.spw.ai.assistant

internal data class ChatGptSignInModelsOutcome(
    val models: List<String>?,
    val feedback: SettingsFeedback
)

internal data class ChatGptSignOutOutcome(
    val authState: ChatGptAuthState,
    val feedback: SettingsFeedback,
    val failed: Boolean
)

/**
 * 纯 ChatGPT 订阅账号登录/退出流程协作者：
 * 不持有 Compose 状态、执行器或控制器锁，请求身份校验与 UI 投影仍由 [EmbeddedUiController] 统一负责。
 */
internal class ChatGptAccountFlow(
    private val authService: ChatGptAuthService,
    private val presetSettings: PresetSettingsFlow,
    private val signInOperation: ((String) -> Unit, () -> Boolean) -> ChatGptAuthState
) {
    fun loadState(): ChatGptAuthState = authService.loadState()

    fun cancelPendingSignIn() = authService.cancelPendingSignIn()

    fun storageWarning(): String? = authService.storageWarning()

    fun signIn(
        onStatus: (String) -> Unit,
        isCancelled: () -> Boolean
    ): Result<ChatGptAuthState> = try {
        Result.success(signInOperation(onStatus, isCancelled))
    } catch (error: Exception) {
        if (error is InterruptedException) Thread.currentThread().interrupt()
        Result.failure(error)
    }

    fun fetchSubscriptionModels(
        authState: ChatGptAuthState,
        defaultPlaylistCount: Int
    ): ChatGptSignInModelsOutcome {
        val result = presetSettings.fetchModels(
            AiSettings(
                providerId = ApiProvider.CHATGPT_SUBSCRIPTION.id,
                baseUrl = ApiProvider.CHATGPT_SUBSCRIPTION.defaultBaseUrl,
                apiKey = "",
                model = ApiProvider.CHATGPT_SUBSCRIPTION.defaultModel,
                systemPrompt = "",
                defaultPlaylistCount = defaultPlaylistCount
            )
        )
        val models = result.models
        val text = when {
            models == null -> "已登录 ChatGPT，但模型列表读取失败：${result.feedback.text}"
            models.isEmpty() -> "已登录 ChatGPT，但服务未返回可用模型，可稍后重新拉取。"
            else -> "已登录 ChatGPT（${authState.displayAccount()}），拉取到 ${models.size} 个可用模型"
        }
        val tone = if (models.isNullOrEmpty()) StatusTone.WARN else StatusTone.SUCCESS
        return ChatGptSignInModelsOutcome(models = models, feedback = SettingsFeedback(text, tone))
    }

    fun signOut(isCancelled: () -> Boolean): ChatGptSignOutOutcome = try {
        val cleared = authService.signOut(isCancelled = isCancelled)
        ChatGptSignOutOutcome(
            authState = cleared,
            feedback = SettingsFeedback("已退出 ChatGPT 订阅账号登录", StatusTone.NORMAL),
            failed = false
        )
    } catch (error: Exception) {
        if (error is InterruptedException) Thread.currentThread().interrupt()
        ChatGptSignOutOutcome(
            authState = authService.loadState(),
            feedback = SettingsFeedback(
                "退出账号未能保存，请检查本地存储后重试；重启可能恢复旧登录状态。",
                StatusTone.ERROR
            ),
            failed = true
        )
    }
}
