package observatorio.memory

import observatorio.ingestion.IngestionStoreContract

class InMemoryStoreContractTest : IngestionStoreContract() {
    override fun newStore() = InMemoryKnowledgeStore()
}
