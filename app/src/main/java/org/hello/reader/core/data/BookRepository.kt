package org.hello.reader.core.data

import org.hello.reader.core.util.SafePaths
import androidx.room.withTransaction
import java.io.File
import java.time.Instant
import java.time.format.DateTimeParseException
import org.hello.reader.core.database.HelloDatabase
import org.hello.reader.core.database.converter.DatabaseConverters
import org.hello.reader.core.database.dao.BookDao
import org.hello.reader.core.database.dao.BookDownloadDao
import org.hello.reader.core.database.dao.CollectionDao
import org.hello.reader.core.database.dao.SeriesDao
import org.hello.reader.core.database.dao.SyncCheckpointDao
import org.hello.reader.core.database.entity.BookDownloadEntity
import org.hello.reader.core.database.entity.BookEntity
import org.hello.reader.core.database.entity.CollectionEntity
import org.hello.reader.core.database.entity.SeriesEntity
import org.hello.reader.core.database.entity.SyncCheckpointEntity
import org.hello.reader.core.engine.BookContentCache
import org.hello.reader.core.error.AppErrorException
import org.hello.reader.core.error.toAppError
import org.hello.reader.core.util.AppLog
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookCollection
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.BookSeriesEntry
import org.hello.reader.core.model.CollectionGroupedBooks
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.model.HomeShelfConfig
import org.hello.reader.core.model.HomeShelfType
import org.hello.reader.core.model.LocalLibrary
import org.hello.reader.core.model.ReadingStatusItem
import org.hello.reader.core.model.ServerProfile
import org.hello.reader.core.model.Series
import org.hello.reader.core.model.SeriesBookItem
import org.hello.reader.core.model.SeriesWithBooks
import org.hello.reader.core.model.SyncCheckpoint
import org.hello.reader.core.model.SyncConflict
import org.hello.reader.core.model.groupCollectionBooks
import org.hello.reader.core.network.NetworkModule
import org.hello.reader.core.network.NoActiveServerException
import org.hello.reader.core.network.PositionSyncScope
import org.hello.reader.core.network.StorytellerApi
import org.hello.reader.core.network.model.CatalogParser
import org.hello.reader.core.network.model.ReadiumLocationsDto
import org.hello.reader.core.network.model.ReadiumLocatorDto
import org.hello.reader.core.network.model.StorytellerPositionPayloadDto
import org.hello.reader.core.network.model.SyncCheckpointDto
import org.hello.reader.core.security.SecurityVault
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

private val SERVER_UUID_PATTERN = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

/**
 * Multi-tenant offline-first repository for the user's book catalog and reading/listening
 * checkpoints.
 *
 * - Automatically scopes all Room `Flow` queries to the currently active [ServerProfile]
 *   (`serverId` + `userId`), guaranteeing zero data bleed on server switch.
 * - Supports both the `ARCHITECTURE.md` paginated `/api/books` envelope and Storyteller v2's
 *   top-level JSON array response.
 * - Detects bi-directional sync conflicts where local and remote positions differ by > 60s
 *   and surfaces them in [pendingConflicts] so the UI can prompt the user.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BookRepository(
    private val api: StorytellerApi,
    private val bookDao: BookDao,
    private val checkpointDao: SyncCheckpointDao,
    private val vault: SecurityVault,
    private val seriesDao: SeriesDao? = null,
    private val collectionDao: CollectionDao? = null,
    private val database: HelloDatabase? = null,
    private val converters: DatabaseConverters = DatabaseConverters(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val filesDir: File? = null,
    private val downloadDao: BookDownloadDao? = null,
    private val onCheckpointSaved: ((SyncCheckpoint) -> Unit)? = null,
) {
    private val serverBookUuids = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val effectiveDownloadDao get() = downloadDao ?: database?.bookDownloadDao()

    // Serialize requests for a book without delaying local saves behind the network.
    private val positionSyncLocks = Array(16) { Mutex() }
    private val checkpointLock = Mutex()

    private val _pendingConflicts = MutableStateFlow<List<SyncConflict>>(emptyList())

    /** Position conflicts awaiting the reader’s choice. */
    val pendingConflicts: StateFlow<List<SyncConflict>> = _pendingConflicts.asStateFlow()

    /** Observes all books for the currently active server profile, plus any imported local books. */
    fun observeLibrary(): Flow<List<Book>> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null) {
                bookDao.observeLocalBooks()
                    .map { entities -> entities.map { it.toDomain(converters) } }
            } else {
                bookDao.observeBooks(profile.id, profile.userId)
                    .map { entities -> entities.map { it.toDomain(converters) } }
            }
        }

    /** Observes in-progress books for the Hero "Continue" Carousel. */
    fun observeContinueReading(): Flow<List<Book>> =
        vault.activeProfile.flatMapLatest { profile ->
            val flow = if (profile == null) {
                bookDao.observeLocalContinueReading()
            } else {
                bookDao.observeContinueReading(profile.id, profile.userId)
            }
            flow.map { entities ->
                entities.map { it.toDomain(converters) }.filter { !it.isRead && !it.isToRead }
            }
        }

    /** Observes books filtered by [BookMediaType] (`READALOUD`, `EBOOK_ONLY`, `AUDIO_ONLY`). */
    fun observeBooksByMediaType(mediaType: BookMediaType): Flow<List<Book>> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null) {
                bookDao.observeLocalBooksByMediaType(mediaType)
                    .map { entities -> entities.map { it.toDomain(converters) } }
            } else {
                bookDao.observeBooksByMediaType(profile.id, profile.userId, mediaType)
                    .map { entities -> entities.map { it.toDomain(converters) } }
            }
        }

    /** Observes downloaded books available offline for the active server profile. */
    fun observeDownloadedBooks(): Flow<List<Book>> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null) {
                bookDao.observeLocalBooksByDownloadStatus(DownloadStatus.DOWNLOADED)
                    .map { entities -> entities.map { it.toDomain(converters) } }
            } else {
                bookDao.observeBooksByDownloadStatus(profile.id, profile.userId, DownloadStatus.DOWNLOADED)
                    .map { entities -> entities.map { it.toDomain(converters) } }
            }
        }

    /** Observes book IDs for which a readaloud format has been downloaded. */
    fun observeDownloadedReadaloudIds(): Flow<Set<String>> =
        vault.activeProfile.flatMapLatest { profile ->
            val dao = effectiveDownloadDao
            if (dao == null) {
                flowOf(emptySet())
            } else {
                val serverId = profile?.id ?: LocalLibrary.SERVER_ID
                val userId = profile?.userId ?: LocalLibrary.USER_ID
                val remoteFlow = dao.observeAllDownloads(serverId, userId).map { list ->
                    list.filter { it.format == BookMediaType.READALOUD && it.downloadStatus == DownloadStatus.DOWNLOADED }
                        .map { it.bookId }
                        .toSet()
                }
                val localFlow = dao.observeAllDownloads(LocalLibrary.SERVER_ID, LocalLibrary.USER_ID).map { list ->
                    list.filter { it.format == BookMediaType.READALOUD && it.downloadStatus == DownloadStatus.DOWNLOADED }
                        .map { it.bookId }
                        .toSet()
                }
                combine(remoteFlow, localFlow) { remote, local -> remote + local }
            }
        }

    /** Observes all sync checkpoints keyed by `bookId` for the active server profile or local books. */
    fun observeCheckpoints(): Flow<Map<String, SyncCheckpoint>> =
        vault.activeProfile.flatMapLatest { profile ->
            val local = checkpointDao.observeAllCheckpoints(LocalLibrary.SERVER_ID, LocalLibrary.USER_ID)
            if (profile == null) {
                local.map { list -> list.associate { it.bookId to it.toDomain() } }
            } else {
                // Local books are shown alongside the server's, so their progress must be too.
                combine(checkpointDao.observeAllCheckpoints(profile.id, profile.userId), local) { remote, mine ->
                    (mine + remote).associate { it.bookId to it.toDomain() }
                }
            }
        }

    /**
     * Fetches the remote catalog from the active Storyteller server (supporting both
     * `ARCHITECTURE.md` paginated JSON and Storyteller v2 JSON array format) and merges
     * it into Room while preserving local download status, file paths, and `lastOpenedAt`.
     */
    suspend fun refreshCatalog(): Result<List<Book>> = try {
        val profile = vault.activeProfile.value ?: throw NoActiveServerException()
        var response = try {
            api.listBooksV2Raw()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (response == null || response.code() == 404 || response.code() == 405) {
            response = api.listBooksRaw()
        }
        if (!response.isSuccessful) {
            throw IllegalStateException("Catalog request failed with HTTP ${response.code()}")
        }
        val rawBody = response.body()?.string()?.trim().orEmpty()
        val catalogResult = CatalogParser.parseFull(rawBody, profile.id, profile.userId, profile.baseUrl)
        val remoteBooks = catalogResult.books

        val existingById = bookDao.getBooksSnapshot(profile.id, profile.userId)
            .associateBy { it.id }
        val now = clock()

        val mergedEntities = remoteBooks.map { remote ->
            val existing = existingById[remote.id]
            BookEntity(
                id = remote.id,
                serverId = profile.id,
                userId = profile.userId,
                title = remote.title,
                authors = converters.fromStringList(remote.authors),
                narrators = converters.fromStringList(remote.narrators),
                coverUrl = remote.coverUrl,
                description = remote.description,
                mediaType = if (existing != null && existing.downloadStatus == DownloadStatus.DOWNLOADED) existing.mediaType else remote.mediaType,
                durationSeconds = remote.durationSeconds,
                totalChapters = remote.totalChapters,
                downloadStatus = existing?.downloadStatus ?: DownloadStatus.NOT_DOWNLOADED,
                downloadProgress = existing?.downloadProgress ?: 0f,
                localFilePath = existing?.localFilePath,
                localAudioPath = existing?.localAudioPath,
                sha256Checksum = existing?.sha256Checksum,
                tags = converters.fromStringList(remote.tags),
                createdAt = existing?.createdAt ?: now,
                lastOpenedAt = existing?.lastOpenedAt,
                hasReadaloud = remote.hasReadaloud,
                hasEbook = remote.hasEbook,
                hasAudiobook = remote.hasAudiobook,
                readingStatus = if (remote.readingStatus?.lowercase() in listOf("none", "no status", "")) "to_read" else remote.readingStatus,
                readingStatusLabel = if (remote.readingStatus?.lowercase() in listOf("none", "no status", "")) "To read" else remote.readingStatusLabel,
                statusUuid = remote.statusUuid ?: existing?.statusUuid,
                // E5: an unsynced local rating wins until it has reached the server.
                rating = if (existing?.ratingDirty == true) existing.rating else (remote.rating ?: existing?.rating),
                ratingDirty = existing?.ratingDirty ?: false,
                publicationDate = remote.publicationDate ?: existing?.publicationDate,
                language = remote.language ?: existing?.language,
                publisher = remote.publisher ?: existing?.publisher,
                isbn = remote.isbn ?: existing?.isbn,
                externalRatings = remote.externalRatings ?: existing?.externalRatings,
            )
        }
        val applyCatalogChanges: suspend () -> Unit = {
            bookDao.upsertBooks(mergedEntities)

            if (seriesDao != null) {
                val seriesEntities = catalogResult.series.map { SeriesEntity.fromDomain(it) }
                if (seriesEntities.isNotEmpty()) {
                    seriesDao.upsertSeries(seriesEntities)
                }
                seriesDao.clearBookSeries(profile.id)
                if (catalogResult.bookSeriesRelations.isNotEmpty()) {
                    seriesDao.upsertBookSeries(catalogResult.bookSeriesRelations)
                }
                val activeSeriesUuids = catalogResult.series.map { it.uuid }
                if (activeSeriesUuids.isNotEmpty()) {
                    seriesDao.pruneOrphanedSeries(profile.id, activeSeriesUuids)
                } else {
                    seriesDao.clearSeries(profile.id)
                }
            }

            if (collectionDao != null) {
                val collectionEntities = catalogResult.collections.map { CollectionEntity.fromDomain(it) }
                if (collectionEntities.isNotEmpty()) {
                    collectionDao.upsertCollections(collectionEntities)
                }
                collectionDao.clearBookCollections(profile.id)
                if (catalogResult.bookCollectionRelations.isNotEmpty()) {
                    collectionDao.upsertBookCollections(catalogResult.bookCollectionRelations)
                }
                val activeCollUuids = catalogResult.collections.map { it.uuid }
                if (activeCollUuids.isNotEmpty()) {
                    collectionDao.pruneOrphanedCollections(profile.id, activeCollUuids)
                } else {
                    collectionDao.clearCollections(profile.id)
                }
            }
        }

        if (database != null) {
            database.withTransaction {
                applyCatalogChanges()
                bookDao.healInvalidReadingStatuses()
            }
        } else {
            applyCatalogChanges()
            bookDao.healInvalidReadingStatuses()
        }

        // E5: the server is reachable now, so retry any ratings that didn't get through earlier.
        pushDirtyRatings()
        Result.success(mergedEntities.map { it.toDomain(converters) })
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(AppErrorException(e.toAppError(), e))
    }

    /** Observes all series for the active server profile. */
    fun observeSeries(): Flow<List<Series>> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null || seriesDao == null) flowOf(emptyList())
            else seriesDao.observeSeries(profile.id, profile.userId).map { list -> list.map { it.toDomain() } }
        }

    /** Observes all book-series cross references for the active server profile. */
    fun observeAllBookSeries(): Flow<List<org.hello.reader.core.database.entity.BookSeriesCrossRef>> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null || seriesDao == null) flowOf(emptyList())
            else seriesDao.observeAllBookSeries(profile.id)
        }

    /** Observes details of a series including all its books in series order. */
    fun observeSeriesDetail(seriesUuid: String): Flow<SeriesWithBooks?> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null || seriesDao == null) flowOf(null)
            else {
                combine(
                    seriesDao.observeSeriesByUuid(profile.id, seriesUuid),
                    seriesDao.observeBooksForSeries(profile.id, profile.userId, seriesUuid),
                ) { seriesEntity, bookItems ->
                    if (seriesEntity == null) null
                    else {
                        val books = bookItems.map { item ->
                            SeriesBookItem(
                                book = item.book.toDomain(converters),
                                position = item.position,
                                featured = item.featured,
                            )
                        }
                        SeriesWithBooks(
                            series = seriesEntity.toDomain().copy(totalBooks = books.size),
                            books = books,
                        )
                    }
                }
            }
        }

    /** Observes all collections for the active server profile. */
    fun observeCollections(): Flow<List<BookCollection>> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null || collectionDao == null) flowOf(emptyList())
            else collectionDao.observeCollections(profile.id, profile.userId).map { list -> list.map { it.toDomain() } }
        }

    /** Observes all book-collection cross references for the active server profile. */
    fun observeAllBookCollections(): Flow<List<org.hello.reader.core.database.entity.BookCollectionCrossRef>> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null || collectionDao == null) flowOf(emptyList())
            else collectionDao.observeAllBookCollections(profile.id)
        }

    /** Observes details of a collection with books grouped by series in series order, followed by standalone books. */
    fun observeCollectionDetail(collectionUuid: String): Flow<CollectionGroupedBooks?> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null || collectionDao == null) flowOf(null)
            else {
                combine(
                    collectionDao.observeCollectionByUuid(profile.id, collectionUuid),
                    collectionDao.observeBooksForCollection(profile.id, profile.userId, collectionUuid),
                    seriesDao?.observeSeries(profile.id, profile.userId) ?: flowOf(emptyList()),
                    seriesDao?.observeAllBookSeries(profile.id) ?: flowOf(emptyList()),
                ) { collEntity, booksInColl, allSeries, allRefs ->
                    if (collEntity == null) null
                    else {
                        val books = booksInColl.map { it.toDomain(converters) }
                        val seriesMap = allSeries.associate { it.uuid to it.toDomain() }
                        val seriesNamesByUuid = allSeries.associate { it.uuid to it.name }
                        val refsByBookId = allRefs.groupBy { it.bookId }
                        val bookSeriesEntries = books.associate { b ->
                            b.id to refsByBookId[b.id].orEmpty().map { ref ->
                                BookSeriesEntry(
                                    seriesUuid = ref.seriesUuid,
                                    seriesName = seriesNamesByUuid[ref.seriesUuid].orEmpty(),
                                    position = ref.position,
                                    featured = ref.featured,
                                )
                            }
                        }
                        groupCollectionBooks(
                            collection = collEntity.toDomain().copy(totalBooks = books.size),
                            books = books,
                            bookSeriesEntries = bookSeriesEntries,
                            seriesMap = seriesMap,
                        )
                    }
                }
            }
        }

    /** Observes series memberships for a specific book. */
    fun observeSeriesForBook(bookId: String): Flow<List<BookSeriesEntry>> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null || seriesDao == null) flowOf(emptyList())
            else seriesDao.observeSeriesForBook(profile.id, bookId).map { list ->
                list.map {
                    BookSeriesEntry(
                        seriesUuid = it.seriesUuid,
                        seriesName = it.seriesName,
                        position = it.position,
                        featured = it.featured,
                    )
                }
            }
        }

    /** Observes collections containing a specific book. */
    fun observeCollectionsForBook(bookId: String): Flow<List<BookCollection>> =
        vault.activeProfile.flatMapLatest { profile ->
            if (profile == null || collectionDao == null) flowOf(emptyList())
            else collectionDao.observeCollectionsForBook(profile.id, bookId).map { list ->
                list.map { it.toDomain() }
            }
        }

    /** Marks a book as opened now so it surfaces in the Hero "Continue" Carousel. */
    suspend fun markBookOpened(bookId: String) {
        val now = clock()
        if (LocalLibrary.isLocalBookId(bookId)) {
            bookDao.updateLastOpenedAt(bookId, LocalLibrary.SERVER_ID, LocalLibrary.USER_ID, now)
            return
        }
        val profile = vault.activeProfile.value ?: return
        bookDao.updateLastOpenedAt(bookId, profile.id, profile.userId, now)
    }

    /** Marks a book (and its per-format download row) as [DownloadStatus.QUEUED] in Room immediately when a download is requested. */
    suspend fun markDownloadQueued(book: Book, format: BookMediaType? = null) {
        val userId = book.userId.ifEmpty { vault.activeProfile.value?.userId.orEmpty() }
        bookDao.updateDownloadProgress(
            bookId = book.id,
            serverId = book.serverId,
            userId = userId,
            status = DownloadStatus.QUEUED,
            progress = 0f,
        )
        val dao = effectiveDownloadDao ?: return
        val targetFormat = format ?: book.mediaType
        val existing = dao.getDownload(book.id, book.serverId, userId, targetFormat)
        if (existing?.downloadStatus != DownloadStatus.DOWNLOADED) {
            val now = clock()
            dao.upsertDownload(
                BookDownloadEntity(
                    bookId = book.id,
                    serverId = book.serverId,
                    userId = userId,
                    format = targetFormat,
                    localPath = existing?.localPath.orEmpty(),
                    sizeBytes = existing?.sizeBytes ?: 0L,
                    downloadStatus = DownloadStatus.QUEUED,
                    downloadProgress = 0f,
                    sha256 = existing?.sha256,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                ),
            )
        }
    }

    /** Updates the media type of a book in Room (e.g. when the user downloads it as EBOOK_ONLY or AUDIO_ONLY). */
    suspend fun updateBookMediaType(book: Book, mediaType: BookMediaType) {
        val userId = book.userId.ifEmpty { vault.activeProfile.value?.userId.orEmpty() }
        bookDao.updateMediaType(book.id, book.serverId, userId, mediaType)
    }

    /** Resets a book's download status to [DownloadStatus.NOT_DOWNLOADED] (or restores remaining downloaded formats) upon cancellation. */
    suspend fun markDownloadCancelled(book: Book) {
        val userId = book.userId.ifEmpty { vault.activeProfile.value?.userId.orEmpty() }
        val currentBook = bookDao.getBookById(book.id, book.serverId, userId)
        val dao = effectiveDownloadDao
        val allDownloads = dao?.getDownloadsForBook(book.id, book.serverId, userId).orEmpty()
        allDownloads.filter { it.downloadStatus != DownloadStatus.DOWNLOADED }.forEach { stale ->
            dao?.deleteDownload(book.id, book.serverId, userId, stale.format)
        }
        val remaining = allDownloads.filter { it.downloadStatus == DownloadStatus.DOWNLOADED }

        val readaloudDownload = remaining.firstOrNull { it.format == BookMediaType.READALOUD }
        val ebookDownload = remaining.firstOrNull { it.format == BookMediaType.EBOOK_ONLY }
        val audioDownload = remaining.firstOrNull { it.format == BookMediaType.AUDIO_ONLY }

        val effectiveTextPath = readaloudDownload?.localPath
            ?: ebookDownload?.localPath
            ?: currentBook?.localFilePath
            ?: book.localFilePath
        val effectiveAudioPath = audioDownload?.localPath
            ?: currentBook?.localAudioPath
            ?: book.localAudioPath
        val hasExisting = remaining.isNotEmpty() || effectiveTextPath != null || effectiveAudioPath != null
        val effectiveSha256 = readaloudDownload?.sha256
            ?: ebookDownload?.sha256
            ?: audioDownload?.sha256
            ?: if (hasExisting) (currentBook?.sha256Checksum ?: book.sha256Checksum) else null

        bookDao.updateDownloadStatus(
            bookId = book.id,
            serverId = book.serverId,
            userId = userId,
            status = if (hasExisting) DownloadStatus.DOWNLOADED else DownloadStatus.NOT_DOWNLOADED,
            progress = if (hasExisting) 1.0f else 0f,
            path = effectiveTextPath,
            audioPath = effectiveAudioPath,
            sha256 = effectiveSha256,
        )
    }

    suspend fun getReadingStatuses(): List<ReadingStatusItem> {
        vault.activeProfile.value ?: return ReadingStatusItem.DEFAULT_STATUSES
        return try {
            val response = api.getStatusesV2Raw()
            if (response.isSuccessful) {
                val bodyStr = response.body()?.string()?.trim().orEmpty()
                if (bodyStr.isNotEmpty()) {
                    val element = NetworkModule.json.parseToJsonElement(bodyStr)
                    val array = when (element) {
                        is kotlinx.serialization.json.JsonArray -> element
                        is kotlinx.serialization.json.JsonObject -> (element["statuses"] ?: element["items"]) as? kotlinx.serialization.json.JsonArray
                        else -> null
                    }
                    if (array != null) {
                        val parsed = array.mapNotNull { item ->
                            if (item !is kotlinx.serialization.json.JsonObject) return@mapNotNull null
                            val uuid = (item["uuid"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                                ?: (item["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
                            val name = (item["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                                ?: (item["slug"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: uuid
                            val label = (item["label"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                                ?: (item["title"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: name
                            val desc = (item["description"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                            if (name.equals("none", ignoreCase = true) || label.equals("no status", ignoreCase = true)) return@mapNotNull null
                            ReadingStatusItem(uuid = uuid, name = name, label = label, description = desc, isServerStatus = true)
                        }
                        if (parsed.isNotEmpty()) return parsed
                    }
                }
            }
            emptyList()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun updateBookReadingStatus(bookId: String, statusItem: ReadingStatusItem?): Result<Unit> {
        if (statusItem == null) {
            return Result.failure(IllegalArgumentException("Storyteller does not support removing reading status"))
        }
        val isLocal = LocalLibrary.isLocalBookId(bookId)
        val profile = vault.activeProfile.value
        val serverId = if (isLocal) LocalLibrary.SERVER_ID else (profile?.id ?: LocalLibrary.SERVER_ID)
        val userId = if (isLocal) LocalLibrary.USER_ID else (profile?.userId ?: LocalLibrary.USER_ID)
        val previous = bookDao.getBookById(bookId, serverId, userId)

        bookDao.updateReadingStatus(
            bookId = bookId,
            serverId = serverId,
            userId = userId,
            status = statusItem.name,
            label = statusItem.label,
            statusUuid = statusItem.uuid,
        )

        if (profile != null && !isLocal) {
            if (!statusItem.isServerStatus) {
                return Result.success(Unit)
            }
            try {
                val body = buildJsonObject { put("status", statusItem.uuid) }
                val response = api.updateBookStatus(serverBookUuid(bookId, profile), body)
                if (!response.isSuccessful && response.code() != 204 && response.code() != 200) {
                    bookDao.updateReadingStatus(
                        bookId = bookId,
                        serverId = serverId,
                        userId = userId,
                        status = previous?.readingStatus,
                        label = previous?.readingStatusLabel,
                        statusUuid = previous?.statusUuid,
                    )
                    return Result.failure(java.io.IOException("Server rejected reading status update: HTTP ${response.code()}"))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                bookDao.updateReadingStatus(
                    bookId = bookId,
                    serverId = serverId,
                    userId = userId,
                    status = previous?.readingStatus,
                    label = previous?.readingStatusLabel,
                    statusUuid = previous?.statusUuid,
                )
                return Result.failure(e)
            }
        }
        return Result.success(Unit)
    }

    suspend fun setBookRating(bookId: String, rating: Float?) {
        val isLocal = LocalLibrary.isLocalBookId(bookId)
        val profile = vault.activeProfile.value
        val serverId = if (isLocal) LocalLibrary.SERVER_ID else (profile?.id ?: LocalLibrary.SERVER_ID)
        val userId = if (isLocal) LocalLibrary.USER_ID else (profile?.userId ?: LocalLibrary.USER_ID)
        // E5: marked unsynced first, so a failed push is retried and never overwritten by a refresh.
        val needsPush = profile != null && !isLocal
        bookDao.updateBookRating(bookId, serverId, userId, rating, dirty = needsPush)
        if (needsPush && pushRating(bookId, rating, profile!!)) {
            bookDao.markRatingSynced(bookId, serverId, userId)
        }
    }

    /** Sends one rating to the server. True only if the server accepted it. */
    private suspend fun pushRating(bookId: String, rating: Float?, profile: ServerProfile): Boolean = try {
        val bookUuid = serverBookUuid(bookId, profile)
        val response = if (rating == null || rating <= 0f) {
            api.deleteBookRating(bookUuid)
        } else {
            api.setBookRating(bookUuid, mapOf("rating" to rating))
        }
        response.isSuccessful
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        org.hello.reader.core.util.AppLog.w("BookRepository", "Rating push failed; will retry on next refresh", e)
        false
    }

    /** E5: retries ratings that haven't reached the server yet (called after each catalog refresh). */
    suspend fun pushDirtyRatings() {
        val profile = vault.activeProfile.value ?: return
        for (entity in bookDao.getDirtyRatings(profile.id, profile.userId)) {
            if (pushRating(entity.id, entity.rating, profile)) {
                bookDao.markRatingSynced(entity.id, profile.id, profile.userId)
            }
        }
    }

    /**
     * Storyteller's status and rating routes look books up by UUID only, while the library lists
     * give the numeric id. Resolves (and remembers) the UUID through the v2 book route.
     */
    private suspend fun serverBookUuid(bookId: String, profile: ServerProfile): String {
        if (SERVER_UUID_PATTERN.matches(bookId)) return bookId
        val key = "${profile.id}_${profile.userId}_$bookId"
        serverBookUuids[key]?.let { return it }
        val response = api.getBookV2Raw(bookId)
        if (!response.isSuccessful) {
            throw java.io.IOException("Couldn't look up the book on the server: HTTP ${response.code()}")
        }
        val element = NetworkModule.json.parseToJsonElement(response.body()?.string().orEmpty().ifBlank { "{}" })
        val uuid = ((element as? JsonObject)?.get("uuid") as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: throw java.io.IOException("The server didn't return an id for this book")
        serverBookUuids[key] = uuid
        return uuid
    }

    fun activeProfileKey(): String? = vault.activeProfile.value?.let { "${it.id}_${it.userId}" }

    suspend fun fetchServerHomeSections(): List<HomeShelfConfig> {
        vault.activeProfile.value ?: return emptyList()
        return try {
            val response = api.getHomeSectionsV2Raw()
            if (!response.isSuccessful) return emptyList()

            val bodyStr = response.body()?.string()?.trim().orEmpty()
            if (bodyStr.isEmpty()) return emptyList()

            val element = NetworkModule.json.parseToJsonElement(bodyStr)
            val array = when (element) {
                is JsonArray -> element
                is JsonObject -> (element["sections"] ?: element["items"]) as? JsonArray
                else -> null
            } ?: return emptyList()

            val ignoredKinds = setOf("getStarted", "hero", "stats", "addSection")

            array.mapNotNull { item ->
                if (item !is JsonObject) return@mapNotNull null
                val enabled = (item["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true
                if (!enabled) return@mapNotNull null

                val kind = (item["kind"] as? JsonPrimitive)?.content.orEmpty()
                if (kind in ignoredKinds) return@mapNotNull null

                val uuid = (item["uuid"] as? JsonPrimitive)?.content
                    ?: (item["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val shelfUuid = (item["shelfUuid"] as? JsonPrimitive)?.content
                val name = (item["name"] as? JsonPrimitive)?.content
                    ?: (item["title"] as? JsonPrimitive)?.content

                when {
                    kind == "currentlyReading" -> {
                        HomeShelfConfig(
                            id = "server_$uuid",
                            title = name ?: "Continue reading",
                            type = HomeShelfType.CONTINUE_READING,
                            serverSectionId = uuid,
                        )
                    }
                    kind == "recentlyAdded" -> {
                        HomeShelfConfig(
                            id = "server_$uuid",
                            title = name ?: "Recently added",
                            type = HomeShelfType.RECENTLY_ADDED,
                            serverSectionId = uuid,
                        )
                    }
                    !shelfUuid.isNullOrBlank() || kind == "shelf" -> {
                        val targetShelfUuid = shelfUuid ?: uuid
                        val booksResponse = try {
                            api.getShelfBooksV2Raw(targetShelfUuid)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        val bookIds = if (booksResponse?.isSuccessful == true) {
                            val booksBody = booksResponse.body()?.string()?.trim().orEmpty()
                            if (booksBody.isNotEmpty()) {
                                val booksElem = try {
                                    NetworkModule.json.parseToJsonElement(booksBody)
                                } catch (_: Exception) { null }
                                val booksArray = when (booksElem) {
                                    is JsonArray -> booksElem
                                    is JsonObject -> (booksElem["books"] ?: booksElem["items"]) as? JsonArray
                                    else -> null
                                }
                                booksArray?.mapNotNull { b ->
                                    when (b) {
                                        is JsonObject -> (b["id"] as? JsonPrimitive)?.content
                                            ?: (b["uuid"] as? JsonPrimitive)?.content
                                        is JsonPrimitive -> b.content
                                        else -> null
                                    }
                                } ?: emptyList()
                            } else emptyList()
                        } else emptyList()

                        HomeShelfConfig(
                            id = "server_$uuid",
                            title = name ?: "Shelf",
                            type = HomeShelfType.SERVER_SECTION,
                            serverSectionId = uuid,
                            bookIds = bookIds,
                        )
                    }
                    else -> null
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun observeDownloadsForBook(bookId: String): Flow<List<BookDownloadEntity>> {
        val dao = effectiveDownloadDao ?: return flowOf(emptyList())
        if (LocalLibrary.isLocalBookId(bookId)) {
            return dao.observeDownloadsForBook(bookId, LocalLibrary.SERVER_ID, LocalLibrary.USER_ID)
        }
        return vault.activeProfile.flatMapLatest { profile ->
            val serverId = profile?.id ?: LocalLibrary.SERVER_ID
            val userId = profile?.userId ?: LocalLibrary.USER_ID
            dao.observeDownloadsForBook(bookId, serverId, userId)
        }
    }

    suspend fun calculateTotalSizeForBooks(bookIds: List<String>): Long {
        val serverId = vault.activeProfile.value?.id ?: LocalLibrary.SERVER_ID
        val userId = vault.activeProfile.value?.userId ?: LocalLibrary.USER_ID
        val downloads = effectiveDownloadDao?.getDownloadsForBooks(bookIds, serverId, userId) ?: emptyList()
        var total = downloads.sumOf { it.sizeBytes }
        if (total == 0L) {
            for (d in downloads) {
                val f = File(d.localPath)
                if (f.exists()) {
                    total += if (f.isDirectory) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else f.length()
                }
            }
        }
        return total
    }

    suspend fun removeDownload(book: Book, format: BookMediaType? = null) {
        val userId = book.userId.ifEmpty { vault.activeProfile.value?.userId.orEmpty() }
        val downloadDao = effectiveDownloadDao
        val cacheSiblingDir = filesDir?.parentFile?.let { File(it, "cache") }
        if (format != null) {
            val currentBook = bookDao.getBookById(book.id, book.serverId, userId)
            val download = downloadDao?.getDownload(book.id, book.serverId, userId, format)
            if (download != null) {
                BookContentCache.evictForSourcePaths(listOf(download.localPath), cacheSiblingDir, filesDir)
                SafePaths.deleteInsideAppDirs(filesDir, download.localPath)
                downloadDao.deleteDownload(book.id, book.serverId, userId, format)
            } else {
                val legacyPath = if (format == BookMediaType.AUDIO_ONLY) {
                    currentBook?.localAudioPath ?: book.localAudioPath
                } else {
                    currentBook?.localFilePath ?: book.localFilePath
                }
                if (legacyPath != null) {
                    BookContentCache.evictForSourcePaths(listOf(legacyPath), cacheSiblingDir, filesDir)
                    SafePaths.deleteInsideAppDirs(filesDir, legacyPath)
                }
            }
            val remaining = downloadDao?.getDownloadsForBook(book.id, book.serverId, userId)
                ?.filter { it.downloadStatus == DownloadStatus.DOWNLOADED } ?: emptyList()

            val readaloudDownload = remaining.firstOrNull { it.format == BookMediaType.READALOUD }
            val ebookDownload = remaining.firstOrNull { it.format == BookMediaType.EBOOK_ONLY }
            val audioDownload = remaining.firstOrNull { it.format == BookMediaType.AUDIO_ONLY }

            val preservedTextPath = if (format == BookMediaType.AUDIO_ONLY) {
                currentBook?.localFilePath ?: book.localFilePath
            } else {
                null
            }
            val preservedAudioPath = if (format != BookMediaType.AUDIO_ONLY) {
                currentBook?.localAudioPath ?: book.localAudioPath
            } else {
                null
            }

            val effectiveTextPath = readaloudDownload?.localPath ?: ebookDownload?.localPath ?: preservedTextPath
            val effectiveAudioPath = audioDownload?.localPath ?: preservedAudioPath
            val hasRemaining = remaining.isNotEmpty() || effectiveTextPath != null || effectiveAudioPath != null
            val status = if (hasRemaining) DownloadStatus.DOWNLOADED else DownloadStatus.NOT_DOWNLOADED
            val effectiveSha256 = readaloudDownload?.sha256
                ?: ebookDownload?.sha256
                ?: audioDownload?.sha256
                ?: if (hasRemaining) (currentBook?.sha256Checksum ?: book.sha256Checksum) else null

            val effectiveMediaType = when {
                readaloudDownload != null -> BookMediaType.READALOUD
                ebookDownload != null -> BookMediaType.EBOOK_ONLY
                effectiveTextPath != null -> {
                    if ((currentBook?.mediaType ?: book.mediaType) == BookMediaType.READALOUD && format != BookMediaType.READALOUD) {
                        BookMediaType.READALOUD
                    } else {
                        BookMediaType.EBOOK_ONLY
                    }
                }
                audioDownload != null || effectiveAudioPath != null -> BookMediaType.AUDIO_ONLY
                else -> book.mediaType
            }

            bookDao.updateMediaType(book.id, book.serverId, userId, effectiveMediaType)
            bookDao.updateDownloadStatus(
                bookId = book.id,
                serverId = book.serverId,
                userId = userId,
                status = status,
                progress = if (hasRemaining) 1.0f else 0f,
                path = effectiveTextPath,
                audioPath = effectiveAudioPath,
                sha256 = effectiveSha256,
            )
        } else {
            val downloads = downloadDao?.getDownloadsForBook(book.id, book.serverId, userId) ?: emptyList()
            BookContentCache.evictForSourcePaths(
                downloads.map { it.localPath } + listOf(book.localFilePath, book.localAudioPath),
                cacheSiblingDir,
                filesDir,
            )
            for (d in downloads) {
                SafePaths.deleteInsideAppDirs(filesDir, d.localPath)
            }
            val baseDir = filesDir
            if (baseDir != null) {
                val bookDir = org.hello.reader.core.download.BookDownloadWorker.bookDirectory(baseDir, book.serverId, book.id)
                if (bookDir != null) {
                    if (bookDir.exists()) bookDir.deleteRecursively()
                } else {
                    AppLog.w("BookRepository", "Refusing to delete unsafe book directory path for bookId=${book.id}, serverId=${book.serverId}")
                }
            }
            downloadDao?.deleteDownloadsForBook(book.id, book.serverId, userId)
            bookDao.clearDownloadPaths(
                bookId = book.id,
                serverId = book.serverId,
                userId = userId,
                clearFilePath = true,
                clearAudioPath = true,
                status = DownloadStatus.NOT_DOWNLOADED,
            )
        }
    }

    suspend fun removeDownloadsBulk(books: List<Book>): Long {
        val bookIds = books.map { it.id }
        val totalFreed = calculateTotalSizeForBooks(bookIds)
        for (book in books) {
            removeDownload(book, null)
        }
        return totalFreed
    }

    /** Saves progress locally before attempting to upload it to Storyteller. */
    suspend fun saveCheckpoint(checkpoint: SyncCheckpoint) {
        val stored = checkpointLock.withLock {
            val previous = storedCheckpoint(checkpoint.bookId, checkpoint.serverId, checkpoint.userId)
            if (previous != null && checkpoint.copy(updatedAt = previous.updatedAt, isDirty = previous.isDirty) == previous) {
                // Periodic and lifecycle saves must not make an unchanged position newer than the cloud.
                return@withLock previous
            }
            val now = clock()
            val updated = checkpoint.copy(updatedAt = now, isDirty = checkpoint.serverId != LocalLibrary.SERVER_ID)
            checkpointDao.upsertCheckpoint(SyncCheckpointEntity.fromDomain(updated))
            bookDao.updateLastOpenedAt(updated.bookId, updated.serverId, updated.userId, now)
            onCheckpointSaved?.invoke(updated)
            val conflict = pendingConflict(updated.bookId, updated.serverId, updated.userId)
            if (conflict != null) recordConflict(conflict.copy(local = updated))
            updated
        }
        val profile = vault.activeProfile.value ?: return
        if (stored.isDirty && matchesProfile(stored, profile)) {
            positionSyncLock(stored.bookId).withLock { pushIfCurrent(stored, profile) }
        }
    }

    /** Reads the latest device position for this copy of the book. */
    suspend fun getSavedCheckpoint(book: Book): SyncCheckpoint? = checkpointLock.withLock {
        storedCheckpoint(book.id, book.serverId, book.userId)
    }

    /**
     * Compares this device's saved position with Storyteller's. A distinct newer cloud position
     * stays pending until the reader chooses which one to use.
     */
    suspend fun syncBookPosition(bookId: String): Result<SyncCheckpoint?> = try {
        val result = if (LocalLibrary.isLocalBookId(bookId)) {
            storedCheckpoint(bookId, LocalLibrary.SERVER_ID, LocalLibrary.USER_ID)
        } else {
            val profile = vault.activeProfile.value
            if (profile == null) null else positionSyncLock(bookId).withLock {
                if (!isActiveProfile(profile)) return@withLock null
                val beforePull = storedCheckpoint(bookId, profile.id, profile.userId)
                val remote = pullRemotePosition(bookId, profile)
                if (!isActiveProfile(profile)) return@withLock null
                val resolved = checkpointLock.withLock {
                    val current = storedCheckpoint(bookId, profile.id, profile.userId)
                    // A reader can turn a page or pause playback while the request is in flight.
                    reconcilePosition(current, remote, allowAdoption = current == beforePull)
                }
                if (resolved?.isDirty == true) {
                    pushIfCurrent(resolved, profile)
                    storedCheckpoint(bookId, profile.id, profile.userId)
                } else resolved
            }
        }
        Result.success(result)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    private suspend fun reconcilePosition(
        local: SyncCheckpoint?,
        remote: SyncCheckpoint?,
        allowAdoption: Boolean = true,
    ): SyncCheckpoint? {
        if (remote == null) return local
        if (local != null) {
            if (remote.updatedAt <= local.updatedAt) return local
            if (local.conflictsWith(remote)) {
                recordConflict(SyncConflict(local.bookId, local, remote))
                return local
            }
            // Keep pending device progress until it uploads or the reader chooses a cloud position.
            if (local.isDirty) return local
            if (pendingConflict(local.bookId, local.serverId, local.userId) != null) return local
        }
        if (!allowAdoption) return local
        checkpointDao.upsertCheckpoint(SyncCheckpointEntity.fromDomain(remote))
        return remote
    }

    fun observePositionConflict(bookId: String): Flow<SyncConflict?> =
        combine(pendingConflicts, vault.activeProfile) { conflicts, profile ->
            profile?.let { active ->
                conflicts.firstOrNull { it.bookId == bookId && matchesProfile(it.local, active) }
            }
        }

    internal fun recordConflict(conflict: SyncConflict) {
        val local = conflict.local
        _pendingConflicts.update { current ->
            current.filterNot { it.matchesPosition(local.bookId, local.serverId, local.userId) } + conflict
        }
    }

    /** Keeps the position picked by the reader even if the network is unavailable. */
    suspend fun resolveConflict(bookId: String, useRemote: Boolean): SyncCheckpoint? {
        val profile = vault.activeProfile.value ?: return null
        return positionSyncLock(bookId).withLock {
            if (!isActiveProfile(profile)) return@withLock null
            val chosen = checkpointLock.withLock choose@{
                val conflict = pendingConflict(bookId, profile.id, profile.userId) ?: return@choose null
                val selected = if (useRemote) conflict.remote else {
                    val cloudTimestamp = conflict.remote.updatedAt.coerceAtMost(Long.MAX_VALUE - 1)
                    val timestamp = maxOf(clock(), conflict.local.updatedAt, cloudTimestamp + 1)
                    conflict.local.copy(isDirty = true, updatedAt = timestamp)
                }
                checkpointDao.upsertCheckpoint(SyncCheckpointEntity.fromDomain(selected))
                _pendingConflicts.update { list ->
                    list.filterNot { it.matchesPosition(bookId, profile.id, profile.userId) }
                }
                selected
            } ?: return@withLock null

            if (chosen.isDirty) pushIfCurrent(chosen, profile)
            chosen
        }
    }

    private fun positionSyncLock(bookId: String): Mutex =
        positionSyncLocks[Math.floorMod(bookId.hashCode(), positionSyncLocks.size)]

    private fun isActiveProfile(profile: ServerProfile): Boolean =
        vault.activeProfile.value?.let { it.id == profile.id && it.userId == profile.userId } == true

    private fun matchesProfile(checkpoint: SyncCheckpoint, profile: ServerProfile): Boolean =
        checkpoint.serverId == profile.id && checkpoint.userId == profile.userId

    private suspend fun storedCheckpoint(bookId: String, serverId: String, userId: String): SyncCheckpoint? =
        checkpointDao.getCheckpoint(bookId, serverId, userId)?.toDomain()

    private fun SyncConflict.matchesPosition(bookId: String, serverId: String, userId: String): Boolean =
        this.bookId == bookId && local.serverId == serverId && local.userId == userId

    private fun pendingConflict(bookId: String, serverId: String, userId: String): SyncConflict? =
        pendingConflicts.value.firstOrNull { it.matchesPosition(bookId, serverId, userId) }

    private suspend fun pushIfCurrent(checkpoint: SyncCheckpoint, profile: ServerProfile) {
        val (bookId, serverId, userId) = checkpoint
        val canPush = checkpointLock.withLock {
            pendingConflict(bookId, serverId, userId) == null &&
                storedCheckpoint(bookId, serverId, userId) == checkpoint
        }
        if (canPush && isActiveProfile(profile)) pushCheckpointInternal(checkpoint, profile)
    }

    private suspend fun markSyncedIfCurrent(checkpoint: SyncCheckpoint) {
        val (bookId, serverId, userId) = checkpoint
        checkpointLock.withLock {
            if (storedCheckpoint(bookId, serverId, userId) == checkpoint) {
                checkpointDao.markSynced(bookId, serverId, userId)
            }
        }
    }

    private suspend fun pullRemotePosition(bookId: String, profile: ServerProfile): SyncCheckpoint? {
        val scope = PositionSyncScope(profile.id, profile.userId)
        val v2Response = try {
            api.getBookPosition(bookId, scope)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (v2Response != null && v2Response.isSuccessful) {
            val raw = v2Response.body()?.string()?.trim().orEmpty()
            val parsed = parseV2PositionPayload(raw, bookId, profile.id, profile.userId)
            if (parsed != null) return parsed
        }
        if (!isActiveProfile(profile)) return null
        val v1Response = try {
            api.pullSyncCheckpoint(bookId, scope)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return if (v1Response != null && v1Response.isSuccessful) {
            v1Response.body()?.takeIf { it.bookId == bookId }?.toDomain(profile.id, profile.userId)
        } else {
            null
        }
    }

    private fun parseV2PositionPayload(raw: String, bookId: String, serverId: String, userId: String): SyncCheckpoint? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "{}") return null
        return try {
            val root = NetworkModule.json.parseToJsonElement(trimmed)
            val posObj = when (root) {
                is JsonArray -> root.firstOrNull() as? JsonObject
                is JsonObject -> {
                    (root["position"] as? JsonObject)
                        ?: (root["data"] as? JsonObject)
                        ?: root
                }
                else -> null
            } ?: return null

            if (posObj.containsKey("book_id") || posObj.containsKey("reading_cfi") || posObj.containsKey("audio_position_ms")) {
                val dto = NetworkModule.json.decodeFromJsonElement(SyncCheckpointDto.serializer(), posObj)
                return dto.takeIf { it.bookId == bookId }?.toDomain(serverId, userId)
            }

            val locatorObj = (posObj["locator"] as? JsonObject) ?: posObj
            val locationsObj = locatorObj["locations"] as? JsonObject

            val fragmentsArray = locationsObj?.get("fragments") as? JsonArray
            val activeSentenceId = fragmentsArray?.firstOrNull()?.let { (it as? JsonPrimitive)?.content }
                ?: (locationsObj?.get("fragments") as? JsonPrimitive)?.content

            val href = (locatorObj["href"] as? JsonPrimitive)?.content
            val totalProgression = (locationsObj?.get("totalProgression") as? JsonPrimitive)?.doubleOrNull?.toFloat()
                ?: (locationsObj?.get("progression") as? JsonPrimitive)?.doubleOrNull?.toFloat()
                ?: 0f
            val percent = (totalProgression * 100f).coerceIn(0f, 100f)

            val timestampMs = sequenceOf("timestamp", "updated_at", "updatedAt")
                .mapNotNull { parsePositionTimestamp(posObj[it] as? JsonPrimitive) }
                .firstOrNull() ?: 0L

            val initialAudioMs = if (activeSentenceId?.startsWith("t=") == true) {
                val sec = activeSentenceId.removePrefix("t=").toDoubleOrNull() ?: 0.0
                (sec * 1000.0).toLong()
            } else 0L

            SyncCheckpoint(
                bookId = bookId,
                serverId = serverId,
                userId = userId,
                readingCfi = href,
                chapterIndex = 0,
                chapterTitle = null,
                audioPositionMs = initialAudioMs,
                totalDurationMs = 0L,
                progressPercent = percent,
                activeSentenceId = activeSentenceId,
                updatedAt = timestampMs,
                isDirty = false,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parsePositionTimestamp(value: JsonPrimitive?): Long? {
        val raw = value?.contentOrNull ?: return null
        val number = raw.toDoubleOrNull()
        if (number != null) {
            if (!number.isFinite() || number <= 0.0) return null
            val millis = if (number < 10_000_000_000.0) number * 1_000 else number
            return millis.takeIf { it < Long.MAX_VALUE.toDouble() }?.toLong()
        }
        return try {
            Instant.parse(raw).toEpochMilli().takeIf { it > 0L }
        } catch (_: DateTimeParseException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
    }

    private suspend fun pushCheckpointInternal(checkpoint: SyncCheckpoint, profile: ServerProfile): Boolean {
        val scope = PositionSyncScope(profile.id, profile.userId)
        return try {
            val totalProg = (checkpoint.progressPercent / 100f).coerceIn(0f, 1f)
            val isAudio = checkpoint.activeSentenceId?.startsWith("t=") == true ||
                checkpoint.readingCfi?.let {
                    val lower = it.lowercase()
                    lower.endsWith(".mp3") || lower.endsWith(".m4b") || lower.endsWith(".m4a") || lower.endsWith(".aac")
                } == true

            val href = checkpoint.readingCfi?.takeIf { !it.startsWith("epubcfi") }
            // Never invent an href for audio or text; if the real resource is unknown, skip pushing
            if (href.isNullOrBlank()) {
                return false
            }

            val mimeType = if (isAudio) mimeTypeForAudio(href) else "application/xhtml+xml"
            val fragments = listOfNotNull(checkpoint.activeSentenceId)
            val timestampMs = checkpoint.updatedAt

            val chapterProg = checkpoint.chapterProgression?.coerceIn(0f, 1f) ?: totalProg

            val v2Payload = StorytellerPositionPayloadDto(
                locator = ReadiumLocatorDto(
                    href = href,
                    type = mimeType,
                    title = checkpoint.chapterTitle,
                    locations = ReadiumLocationsDto(
                        fragments = fragments,
                        totalProgression = totalProg,
                        progression = chapterProg,
                    ),
                ),
                timestamp = timestampMs,
            )

            val v2Response = try {
                api.postBookPosition(checkpoint.bookId, v2Payload, scope)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            if (v2Response != null) {
                if (v2Response.isSuccessful) {
                    markSyncedIfCurrent(checkpoint)
                    return true
                }
                if (v2Response.code() == 409) {
                    if (!isActiveProfile(profile)) return false
                    val remote = pullRemotePosition(checkpoint.bookId, profile)
                    if (remote != null && isActiveProfile(profile)) {
                        checkpointLock.withLock {
                            val current = storedCheckpoint(checkpoint.bookId, checkpoint.serverId, checkpoint.userId)
                            reconcilePosition(current, remote, allowAdoption = current == checkpoint)
                        }
                    }
                    return false
                }
                if (v2Response.code() !in listOf(404, 405, 501)) {
                    return false
                }
            }

            // Fallback for v1 servers
            if (!isActiveProfile(profile)) return false
            val response = api.pushSyncCheckpoint(
                SyncCheckpointDto(
                    bookId = checkpoint.bookId,
                    readingCfi = checkpoint.readingCfi,
                    audioPositionMs = checkpoint.audioPositionMs,
                    totalDurationMs = checkpoint.totalDurationMs,
                    chapterIndex = checkpoint.chapterIndex,
                    chapterTitle = checkpoint.chapterTitle,
                    activeSentenceId = checkpoint.activeSentenceId,
                    progressPercent = checkpoint.progressPercent,
                    timestamp = checkpoint.updatedAt,
                ),
                scope,
            )
            if (response.isSuccessful) {
                markSyncedIfCurrent(checkpoint)
                true
            } else {
                false
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun mimeTypeForAudio(href: String): String {
        val lower = href.lowercase()
        return when {
            lower.endsWith(".m4b") || lower.endsWith(".m4a") -> "audio/mp4"
            lower.endsWith(".aac") -> "audio/aac"
            lower.endsWith(".flac") -> "audio/flac"
            lower.endsWith(".ogg") || lower.endsWith(".opus") -> "audio/ogg"
            else -> "audio/mpeg"
        }
    }

    private fun SyncCheckpointDto.toDomain(serverId: String, userId: String): SyncCheckpoint =
        SyncCheckpoint(
            bookId = bookId,
            serverId = serverId,
            userId = userId,
            readingCfi = readingCfi,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            audioPositionMs = audioPositionMs,
            totalDurationMs = totalDurationMs,
            progressPercent = progressPercent,
            activeSentenceId = activeSentenceId,
            updatedAt = timestamp,
            isDirty = false,
        )
}
