package ai.impo.client

/** The first Power row is the server's default; its selection is stored as null. */
fun ModelCatalog.selectedModel(model: String?): String? = model ?: power.firstOrNull()?.id
fun ModelCatalog.powerChoice(id: String): String? = id.takeUnless { it == power.firstOrNull()?.id }
fun powerModelUpdate(model: String?, activatePower: Boolean = false) = ProfileUpdate(
    mode = if (activatePower) "Power" else null, model = ProfileModelChoice(model),
)
