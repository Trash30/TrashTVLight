package com.trashtv.light.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "cat", primaryKeys = ["kind", "rid"])
data class Cat(val kind: String, val rid: String, val name: String, val hidden: Boolean = false, val pos: Int = 0)

@Entity(tableName = "item", indices = [Index(value = ["kind", "cid"]), Index(value = ["epgId"])])
data class Item(
    @PrimaryKey val id: String,
    val kind: String,          // LIVE | VOD | SERIES
    val rid: String,
    val name: String,
    val cid: String,
    val icon: String?,
    val num: Int,
    val epgId: String?,
    val url: String?,          // M3U only
    val ext: String?,
    val rating: String?,
    val added: Long = 0,
    @ColumnInfo(defaultValue = "0") val archive: Int = 0,   // jours de replay (chaînes), 0 = aucun
)

@Entity(tableName = "fav")
data class Fav(@PrimaryKey val id: String, val added: Long)

@Entity(tableName = "prog")
data class Prog(
    @PrimaryKey val id: String,
    val kind: String,          // LIVE | VOD | EP
    val title: String,
    val sub: String?,
    val poster: String?,
    val url: String,
    val pos: Long,
    val dur: Long,
    val updated: Long,
    val done: Boolean,
)

@Entity(tableName = "epg", indices = [Index(value = ["epgId", "start"])])
data class Epg(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val epgId: String,
    val start: Long,
    val stop: Long,
    val title: String,
    val descr: String?,
)

private const val HIDDEN_LIVE = "cid NOT IN (SELECT rid FROM cat WHERE kind='LIVE' AND hidden=1)"

@Dao
interface AppDao {
    @Query("SELECT * FROM cat WHERE kind=:kind ORDER BY pos") fun cats(kind: String): Flow<List<Cat>>
    @Query("SELECT * FROM cat WHERE kind=:kind ORDER BY pos") suspend fun catsOnce(kind: String): List<Cat>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insCats(l: List<Cat>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insItems(l: List<Item>)
    @Query("DELETE FROM cat WHERE kind=:kind") suspend fun delCats(kind: String)
    @Query("DELETE FROM cat WHERE kind=:kind AND rid=:rid") suspend fun delCat(kind: String, rid: String)
    @Query("SELECT id FROM item WHERE kind=:kind") suspend fun itemIds(kind: String): List<String>
    @Query("DELETE FROM item WHERE id IN (:ids)") suspend fun delItemsByIds(ids: List<String>)
    @Query("DELETE FROM item WHERE kind=:kind") suspend fun delItems(kind: String)
    @Query("UPDATE cat SET hidden=:h WHERE kind=:kind AND rid=:rid") suspend fun setHidden(kind: String, rid: String, h: Boolean)
    @Query("UPDATE cat SET hidden=:h WHERE kind=:kind") suspend fun setAllHidden(kind: String, h: Boolean)

    @Query("SELECT * FROM item WHERE kind=:kind AND cid=:cid ORDER BY num, name") fun items(kind: String, cid: String): Flow<List<Item>>
    @Query("SELECT * FROM item WHERE kind=:kind AND cid NOT IN (SELECT rid FROM cat WHERE kind=:kind AND hidden=1) ORDER BY name")
    fun searchable(kind: String): Flow<List<Item>>
    @Query("SELECT item.* FROM item JOIN fav ON item.id=fav.id WHERE item.kind=:kind ORDER BY CASE WHEN item.kind='LIVE' THEN fav.added ELSE -fav.added END") fun favs(kind: String): Flow<List<Item>>
    @Query("SELECT id FROM fav") fun favIds(): Flow<List<String>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insFav(f: Fav)
    @Query("DELETE FROM fav WHERE id=:id") suspend fun delFav(id: String)
    @Query("SELECT * FROM item WHERE kind='LIVE' AND $HIDDEN_LIVE ORDER BY num, name") suspend fun visibleLive(): List<Item>
    @Query("SELECT * FROM item WHERE kind='LIVE' AND archive>0 AND $HIDDEN_LIVE ORDER BY num, name") fun replayChannels(): Flow<List<Item>>
    @Query("SELECT * FROM item WHERE kind='LIVE' AND num=:n AND $HIDDEN_LIVE LIMIT 1") suspend fun liveByNum(n: Int): Item?
    @Query("SELECT COUNT(*) FROM item") fun countItems(): Flow<Int>
    @Query("SELECT COUNT(*) FROM item") suspend fun countOnce(): Int
    @Query("SELECT * FROM item WHERE kind=:kind AND cid NOT IN (SELECT rid FROM cat WHERE kind=:kind AND hidden=1) ORDER BY added DESC, rowid DESC LIMIT 30")
    fun latest(kind: String): Flow<List<Item>>

    @Query("SELECT * FROM prog WHERE kind<>'LIVE' AND done=0 AND id NOT LIKE 'K~%' ORDER BY updated DESC LIMIT 30") fun continueList(): Flow<List<Prog>>
    @Query("SELECT * FROM prog WHERE kind<>'LIVE' AND done=0 AND id LIKE 'K~%' ORDER BY updated DESC LIMIT 30") fun continueListK(): Flow<List<Prog>>
    @Query("SELECT * FROM prog WHERE kind='LIVE' AND id NOT LIKE 'K~%' ORDER BY updated DESC LIMIT 20") fun recentLive(): Flow<List<Prog>>
    @Query("SELECT * FROM prog WHERE kind='LIVE' AND id LIKE 'K~%' ORDER BY updated DESC LIMIT 20") fun recentLiveK(): Flow<List<Prog>>
    // Mode Kids : favoris séparés (id préfixé K~) et catégories autorisées uniquement.
    // Les titres cochés un par un sont filtrés dans Repo : SQLite limite une requête à 999 variables avant Android 12.
    @Query("SELECT item.* FROM item JOIN fav ON fav.id='K~'||item.id WHERE item.kind=:kind ORDER BY CASE WHEN item.kind='LIVE' THEN fav.added ELSE -fav.added END") fun favsK(kind: String): Flow<List<Item>>
    @Query("SELECT * FROM item WHERE kind=:kind AND cid IN (:cids) ORDER BY name") fun searchableIn(kind: String, cids: List<String>): Flow<List<Item>>
    @Query("SELECT * FROM item WHERE kind=:kind AND cid IN (:cids) ORDER BY added DESC, rowid DESC LIMIT 30") fun latestIn(kind: String, cids: List<String>): Flow<List<Item>>
    @Query("SELECT id FROM item WHERE kind=:kind AND cid IN (:cids) ORDER BY added DESC, rowid DESC") fun latestIdsIn(kind: String, cids: List<String>): Flow<List<String>>
    @Query("SELECT * FROM item WHERE id IN (:ids) ORDER BY added DESC, rowid DESC") suspend fun itemsByIds(ids: List<String>): List<Item>
    @Query("SELECT * FROM item WHERE kind='LIVE' AND cid IN (:cids) ORDER BY num, name") suspend fun liveIn(cids: List<String>): List<Item>
    @Query("SELECT * FROM item WHERE kind='LIVE' AND num=:n AND cid IN (:cids)") suspend fun liveByNumIn(n: Int, cids: List<String>): List<Item>
    @Query("SELECT epg.* FROM epg JOIN item ON item.epgId=epg.epgId JOIN fav ON fav.id='K~'||item.id WHERE epg.start<=:now AND epg.stop>:now")
    suspend fun nowFavK(now: Long): List<Epg>
    @Query("SELECT epg.* FROM epg JOIN item ON item.epgId=epg.epgId JOIN fav ON fav.id='K~'||item.id WHERE epg.stop>:from AND epg.start<:to ORDER BY epg.start")
    suspend fun rangeFavK(from: Long, to: Long): List<Epg>
    @Query("SELECT * FROM prog WHERE id=:id") fun prog(id: String): Flow<Prog?>
    @Query("SELECT * FROM prog WHERE id LIKE :prefix") fun progLike(prefix: String): Flow<List<Prog>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertProg(p: Prog)
    @Query("DELETE FROM prog WHERE id=:id") suspend fun delProg(id: String)
    @Query("DELETE FROM prog WHERE id LIKE :prefix") suspend fun delProgLike(prefix: String)

    @Query("SELECT DISTINCT epgId FROM item WHERE kind='LIVE' AND epgId IS NOT NULL AND epgId<>''") suspend fun epgIds(): List<String>
    @Insert suspend fun insEpg(l: List<Epg>)
    @Query("DELETE FROM epg") suspend fun delEpg()
    @Query("DELETE FROM epg WHERE stop<:t") suspend fun delOldEpg(t: Long)
    @Query("SELECT COUNT(*) FROM epg") suspend fun epgCount(): Int
    @Query("SELECT * FROM epg WHERE epgId=:id AND stop>:now ORDER BY start LIMIT 3") suspend fun nowNext(id: String, now: Long): List<Epg>
    @Query("SELECT epg.* FROM epg JOIN item ON item.epgId=epg.epgId WHERE item.kind='LIVE' AND item.cid=:cid AND epg.start<=:now AND epg.stop>:now")
    suspend fun nowCat(cid: String, now: Long): List<Epg>
    @Query("SELECT epg.* FROM epg JOIN item ON item.epgId=epg.epgId JOIN fav ON fav.id=item.id WHERE epg.start<=:now AND epg.stop>:now")
    suspend fun nowFav(now: Long): List<Epg>
    @Query("SELECT epg.* FROM epg JOIN item ON item.epgId=epg.epgId WHERE item.kind='LIVE' AND item.cid=:cid AND epg.stop>:from AND epg.start<:to ORDER BY epg.start")
    suspend fun rangeCat(cid: String, from: Long, to: Long): List<Epg>
    @Query("SELECT epg.* FROM epg JOIN item ON item.epgId=epg.epgId JOIN fav ON fav.id=item.id WHERE epg.stop>:from AND epg.start<:to ORDER BY epg.start")
    suspend fun rangeFav(from: Long, to: Long): List<Epg>
}

@Database(entities = [Cat::class, Item::class, Fav::class, Prog::class, Epg::class], version = 3, exportSchema = false)
abstract class Db : RoomDatabase() {
    abstract fun dao(): AppDao
}
