package com.eggman.backstage.ui.settings

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.host.hidden
import com.eggman.backstage.ui.Choice
import com.eggman.backstage.ui.ChoiceMenu
import com.eggman.backstage.ui.components.BackstageProgress
import com.eggman.backstage.ui.components.BackstageSwitch
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.ChoiceGroup
import com.eggman.backstage.ui.components.SearchField
import com.eggman.backstage.ui.components.SettingBlock
import com.eggman.backstage.ui.copyToClipboard

/** One sign-in flow per process: it must outlive the screen while the user is in the browser. */
private var chatGptSignIn: ChatGptSignIn? = null

private fun chatGptSignIn(store: BackstageSettingsStore, connectivity: ConnectivityManager): ChatGptSignIn =
    chatGptSignIn ?: ChatGptSignIn(
        save = { store.chatGptTokens = it },
        connectivityRestored = connectivity.signInConnectivityRestored(),
    ).also { chatGptSignIn = it }

@Composable
internal fun ChatGptAccount(store: BackstageSettingsStore, onChanged: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val flow = remember(store, app) { chatGptSignIn(store, app.getSystemService(ConnectivityManager::class.java)) }
    val state by flow.state.collectAsState()
    var tokens by remember(store) { mutableStateOf(store.chatGptTokens) }
    androidx.compose.runtime.LaunchedEffect(state) {
        if (state == ChatGptSignIn.State.Done) { tokens = store.chatGptTokens; onChanged() }
    }
    val t = tokens
    if (t != null) {
        val who = listOf(t.email, t.plan.replaceFirstChar { it.uppercase() }).filter { it.isNotBlank() }.joinToString(" · ")
        Text("Signed in" + if (who.isNotEmpty()) " as $who" else "", style = MaterialTheme.typography.bodyMedium)
        Text("Model calls use your ChatGPT plan's limits.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { flow.signOut(); tokens = null; onChanged() }) { Text("Sign out") }
        return
    }

    when (val s = state) {
        is ChatGptSignIn.State.Code -> {
            Text("2. Copy this code.", style = MaterialTheme.typography.bodyMedium)
            Text(s.device.userCode, style = MaterialTheme.typography.headlineMedium)
            FilledTonalButton(onClick = { copyToClipboard(context, "ChatGPT code", s.device.userCode, sensitive = true) }) {
                Text("Copy code")
            }
            Text("3. Open the sign-in page, sign in to ChatGPT and enter the code.", style = MaterialTheme.typography.bodyMedium)
            FilledTonalButton(onClick = {
                runCatching {
                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(s.device.verificationUrl))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    app.startActivity(intent)
                }
            }) { Text("Open sign-in page") }
            Text("4. Return to Backstage. It connects automatically.", style = MaterialTheme.typography.bodyMedium)
            Text("Waiting for approval…", style = MaterialTheme.typography.bodySmall)
            if (s.networkError == null) BackstageProgress(Modifier.fillMaxWidth())
            else Text(s.networkError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.networkError != null) FilledTonalButton(onClick = flow::retry) { Text("Retry") }
                TextButton(onClick = flow::cancel) { Text("Cancel") }
            }
        }
        ChatGptSignIn.State.Requesting -> {
            Text("Requesting a sign-in code…", style = MaterialTheme.typography.bodyMedium)
            BackstageProgress(Modifier.fillMaxWidth())
            TextButton(onClick = flow::cancel) { Text("Cancel") }
        }
        else -> {
            val failure = s as? ChatGptSignIn.State.Failed
            failure?.let { Text(it.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Text("Use a ChatGPT Plus, Pro, Business or Enterprise subscription.", style = MaterialTheme.typography.bodySmall)
            if (failure?.canRetry != true) Text("1. Tap Get code.", style = MaterialTheme.typography.bodyMedium)
            androidx.compose.material3.Button(onClick = if (failure?.canRetry == true) flow::retry else flow::startCode) {
                Text(if (failure?.canRetry == true) "Retry" else "Get code")
            }
        }
    }
}

@Composable
internal fun ProviderSection(store: BackstageSettingsStore, apiKeyOnly: Boolean = false, credentialsOnly: Boolean = false) {
    SettingsSection("AI provider", "Bring your own key. Requests go straight from this phone to the provider you pick.") {
        if (!PLAY_DISTRIBUTION) {
            var engine by remember { mutableStateOf(store.agentEngine) }
            DisposableEffect(store) {
                val stop = store.observe { if (it == "agent_engine") engine = store.agentEngine }
                onDispose { stop() }
            }
            SettingBlock("Agent engine", if (engine == com.eggman.backstage.data.AgentEngine.OMP)
                "Uses the installed OMP harness and privileged access. Falls back to Backstage when unavailable. omp's own shell tools run with shell-user access."
                else "The native Backstage agent loop.") {
                ChoiceGroup(com.eggman.backstage.data.AgentEngine.entries.map { it to it.label }, engine, { engine = it; store.agentEngine = it })
            }
        }
        val options = if (apiKeyOnly) ProviderOptions.all.filterNot { it.id == com.eggman.backstage.data.Provider.CHATGPT.name || it.id == com.eggman.backstage.data.Provider.FREE.name } else ProviderOptions.all
        var providerId by remember(store) { mutableStateOf(store.providerId) }
        ChoiceGroup(options.map { it.id to it.label }, providerId, { providerId = it; store.providerId = it })
        val option = options.firstOrNull { it.id == providerId } ?: return@SettingsSection
        key(providerId) {
            var apiKey by remember { mutableStateOf(store.apiKey(providerId)) }
            var model by remember { mutableStateOf(store.model(providerId)) }
            var modelDraft by remember { mutableStateOf(model) }
            var url by remember { mutableStateOf(store.baseUrl(providerId)) }
            var showKey by remember { mutableStateOf(false) }
            if (option.note.isNotEmpty()) Text(option.note, style = MaterialTheme.typography.bodySmall)
            val free = providerId == com.eggman.backstage.data.Provider.FREE.name
            if (free) FreeModelsBox(store)
            else if (providerId == com.eggman.backstage.data.Provider.CHATGPT.name) {
                ChatGptAccount(store) { apiKey = store.apiKey(providerId) }
            } else BackstageTextField(apiKey, { apiKey = it; store.setApiKey(providerId, it) }, Modifier.fillMaxWidth(),
                label = { Text(if (option.needsKey) "API key" else "API key (optional)") }, placeholder = { Text(option.keyHint) },
                singleLine = true, visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") } })
            if (!credentialsOnly) {
                ProviderModelsSection(store, providerId, apiKey, url, model) { model = it; modelDraft = it }
                BackstageTextField(modelDraft, { modelDraft = it }, Modifier.fillMaxWidth(),
                    label = { Text("Main model / add model ID") }, supportingText = { Text("Chat uses the main model. Enter an ID and tap Use to add/select it; needs tool calling, vision recommended.") }, singleLine = true,
                    trailingIcon = { TextButton(onClick = {
                        model = modelDraft.trim(); modelDraft = model; store.setModel(providerId, model)
                    }, enabled = modelDraft.isNotBlank()) { Text("Use") } })
            }
            if (!credentialsOnly) SubAgentModelSetting(store, providerId)
            var showEndpoint by remember { mutableStateOf(apiKeyOnly || !PLAY_DISTRIBUTION) }
            if (PLAY_DISTRIBUTION && !apiKeyOnly) TextButton(onClick = { showEndpoint = !showEndpoint }) {
                Text(if (showEndpoint) "Hide advanced endpoint settings" else "Advanced endpoint settings")
            }
            if (showEndpoint && !free) BackstageTextField(url, { url = it; store.setBaseUrl(providerId, it) }, Modifier.fillMaxWidth(),
                label = { Text("Base URL") }, singleLine = true,
                supportingText = {
                    if (PLAY_DISTRIBUTION) ModuleSettingsLogic.insecureWarning(url)?.let { Text(it) }
                })
            if (!credentialsOnly) {
                var ctxText by remember { mutableStateOf(store.contextOverride(providerId)?.toString().orEmpty()) }
                var effective by remember { mutableStateOf(store.contextWindow(providerId)) }
                var caps by remember { mutableStateOf(store.visionSupported(providerId) to store.toolsSupported(providerId)) }
                androidx.compose.runtime.LaunchedEffect(model, apiKey, url) {
                    kotlinx.coroutines.delay(1_000)
                    store.detectContext(providerId)
                    effective = store.contextWindow(providerId)
                    caps = store.visionSupported(providerId) to store.toolsSupported(providerId)
                }
                BackstageTextField(ctxText, { v ->
                    ctxText = v.filter(Char::isDigit).take(9)
                    store.setContextOverride(providerId, ctxText.toLongOrNull())
                    effective = store.contextWindow(providerId)
                }, Modifier.fillMaxWidth(), label = { Text("Context window (tokens)") },
                    placeholder = { Text("Automatic") }, singleLine = true,
                    supportingText = { Text("In use: ${"%,d".format(effective)} tokens" + if (ctxText.isEmpty()) " (from the provider's model list or defaults; type a number to override)" else " (your value)") })
                val visionLabel = if (caps.first) "yes" else "no"
                val toolsLabel = when (caps.second) { true -> "yes"; false -> "no"; null -> "unknown" }
                Text("From the model list — vision: $visionLabel · tools: $toolsLabel", style = MaterialTheme.typography.bodySmall)
                var visionChoice by remember { mutableStateOf(store.visionOverride(providerId)) }
                fun chooseVision(choice: Boolean?) {
                    visionChoice = choice
                    store.setVisionOverride(providerId, choice)
                    effective = store.contextWindow(providerId)
                    caps = store.visionSupported(providerId) to store.toolsSupported(providerId)
                }
                SettingBlock("Vision", when (visionChoice) {
                    null -> "Auto: from the model list, else the model's default."
                    true -> "Screenshots are sent to this model."
                    false -> "No screenshots sent to this model."
                }) { ChoiceGroup(listOf(null to "Auto", true to "On", false to "Off"), visionChoice, ::chooseVision) }
                    TextButton(onClick = { model = option.defaultModel; modelDraft = model; url = option.defaultBaseUrl
                        store.setModel(providerId, model); store.setBaseUrl(providerId, url) }) { Text("Reset to defaults") }
                ProviderOptions.validate(option, apiKey, model, url).forEach {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
internal fun ProviderModelsSection(store: BackstageSettingsStore, providerId: String, apiKey: String, url: String, main: String, onMain: (String) -> Unit) {
    val provider = com.eggman.backstage.data.Provider.parse(providerId) ?: return
    var enabled by remember(store, providerId, main) { mutableStateOf(store.enabledModels(providerId)) }
    var result by remember(store, providerId, apiKey, url) { mutableStateOf<com.eggman.backstage.llm.ModelListResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    DisposableEffect(store, providerId, main) {
        val stop = store.observe { changed ->
            if (changed == "models_enabled_$providerId" || changed == "model_$providerId") enabled = store.enabledModels(providerId)
            if (changed == "model_$providerId") onMain(store.model(providerId))
        }
        onDispose { stop() }
    }
    androidx.compose.runtime.LaunchedEffect(store, providerId, apiKey, url, refresh) {
        loading = true
        try {
            kotlinx.coroutines.delay(1_000)
            result = store.fetchModels(providerId, force = refresh > 0)
        } finally { loading = false }
    }
    val loaded = result as? com.eggman.backstage.llm.ModelListResult.Loaded
    val listed = loaded?.let { (it.models + it.hidden).map { model -> model.id } }.orEmpty()
    val models = (store.modelOptions(providerId) + provider.suggestedModels + listed + enabled.sorted() + main)
        .filter(String::isNotBlank).distinct()
    fun updateEnabled(ids: Set<String>, preferred: String? = null) {
        store.setEnabledModels(providerId, ids, preferred)
        enabled = store.enabledModels(providerId)
        onMain(store.model(providerId))
    }
    Text("Models", style = MaterialTheme.typography.bodyLarge)
    Text("Enable models for omp switching. Backstage chat uses the selected main model.", style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { updateEnabled(models.toSet()) }) { Text("All on") }
        TextButton(onClick = { updateEnabled(emptySet()) }) { Text("All off") }
        TextButton(onClick = { refresh++ }, enabled = !loading) { Text("Reload models") }
    }
    if (loading) BackstageProgress(Modifier.fillMaxWidth())
    when (val r = result) {
        is com.eggman.backstage.llm.ModelListResult.Unavailable -> Text(r.message, style = MaterialTheme.typography.bodySmall)
        is com.eggman.backstage.llm.ModelListResult.KeyRejected -> Text(r.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        else -> Unit
    }
    var modelQuery by remember { mutableStateOf("") }
    var modelsOnlyOn by remember { mutableStateOf(false) }
    SearchField(modelQuery, { modelQuery = it }, "Search models", Modifier.fillMaxWidth())
    Row(Modifier.toggleable(modelsOnlyOn, role = Role.Checkbox, onValueChange = { modelsOnlyOn = it }), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.Checkbox(modelsOnlyOn, null, Modifier.padding(12.dp)); Text("Only enabled", style = MaterialTheme.typography.bodyMedium)
    }
    Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
        models.filter { (!modelsOnlyOn || it in enabled) && (modelQuery.isBlank() || it.contains(modelQuery.trim(), ignoreCase = true)) }.forEach { id ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(modifier = Modifier.semantics { contentDescription = "Use $id as main model" }, selected = main == id, onClick = {
                    store.setModel(providerId, id); enabled = store.enabledModels(providerId); onMain(id)
                }, enabled = id in enabled)
                Column(Modifier.weight(1f)) {
                    val name = if (provider == com.eggman.backstage.data.Provider.FREE) com.eggman.backstage.llm.FreeModels.displayName(id) else id
                    Text(name + if (main == id) " (main)" else "", style = MaterialTheme.typography.bodySmall)
                    val info = loaded?.let { (it.models + it.hidden).firstOrNull { m -> m.id == id } }
                    val known = store.modelCaps(providerId, id)
                    ModelCapsHint(com.eggman.backstage.llm.FreeModels.Caps(info?.context ?: known.context, info?.vision ?: known.vision))
                }
                BackstageSwitch(modifier = Modifier.semantics { contentDescription = "Enable $id" }, checked = id in enabled, onCheckedChange = { on ->
                    val unavailable = listed.isNotEmpty() && listed.none { com.eggman.backstage.data.ModelIds.same(it, main) }
                    val select = id.takeIf { on && (main !in enabled || unavailable) }
                    updateEnabled(if (on) enabled + id else enabled - id, select)
                })
            }
        }
    }
}

@Composable
private fun SubAgentModelSetting(store: BackstageSettingsStore, providerId: String) {
    var selected by remember(providerId) { mutableStateOf(store.subAgentModel(providerId)) }
    ChoiceMenu("Model for subagents", (listOf("") + store.subAgentModels(providerId)).map { Choice(it, it.ifEmpty { "Same as main" }, "") }, selected.orEmpty(), {
        selected = it.ifEmpty { null }
        store.setSubAgentModel(providerId, selected)
    })
}
