package brdzai.search

class LuceneSearchIndexTest : SearchIndexContract() {
    override fun newIndex(): SearchIndex = LuceneSearchIndex.inMemory()
}
