package ai.impo.client

/** The first Power row is the server's default; its selection is stored as null. */
fun ModelCatalog.selectedModel(model: String?): String? = model ?: power.firstOrNull()?.id
fun ModelCatalog.powerChoice(id: String): String? = id.takeUnless { it == power.firstOrNull()?.id }
fun powerModelUpdate(model: String?, activatePower: Boolean = false) = ProfileUpdate(
    mode = if (activatePower) "Power" else null, model = ProfileModelChoice(model),
)
fun modelSummary(mode: String, model: String?, catalog: ModelCatalog?): String {
    if (mode != "Power") return "Balanced"
    val id = model ?: catalog?.power?.firstOrNull()?.id ?: return "Power"
    val name = (catalog?.power.orEmpty() + catalog?.catalog.orEmpty()).firstOrNull { it.id == id }?.name ?: id
    return "Power · $name"
}
fun modelMakerName(maker: String): String = when (maker) {
    "anthropic" -> "Anthropic"; "openai" -> "OpenAI"; "google" -> "Google"; "xai" -> "xAI"; "deepseek" -> "DeepSeek"
    "zhipu" -> "Zhipu"; "alibaba" -> "Alibaba"; "moonshot" -> "Moonshot"; "rebyte" -> "Rebyte"
    else -> "Other"
}
