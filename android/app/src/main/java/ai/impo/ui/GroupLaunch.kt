package ai.impo.ui

import ai.impo.client.Family
import ai.impo.client.OwnerContext
import ai.impo.client.familyOnlyOwner

internal fun needsPersonalSetupWithoutGroup(contextsRead: Boolean, contexts: List<OwnerContext>, family: Family?, refused: Set<String>): Boolean =
    contextsRead && familyOnlyOwner(contexts, family, refused) == null
