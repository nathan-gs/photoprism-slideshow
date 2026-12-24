package photoprism.slideshow

import simplesql as sq
import photoprism.slideshow.domain._
import java.sql.DriverManager
import scalatags.Text.all._


object PhotoprismSlideshowApp extends cask.MainRoutes{

  val dsn = scala.util.Properties.envOrElse("DSN", "")
  val basePath = scala.util.Properties.envOrElse("BASE_PATH", "")
  val cleanBasePath = basePath.stripSuffix("/")
  val interval = scala.util.Properties.envOrElse("INTERVAL", "10").toInt
  val refreshIntervalMs = scala.util.Properties.envOrElse("REFRESH_INTERVAL", "1800").toLong * 1000L
  val photoprismUrl = scala.util.Properties.envOrElse("PHOTOPRISM_URL", "")
  val sqlRandomFunction = {
    if (dsn.contains("mysql"))
      "RAND()"
    else
      "RANDOM()"
  }

  val ds = new sq.DataSource(() => sq.Connection(DriverManager.getConnection(dsn)))

  private val InvalidPhoto = Photo("INVALID_PHOTO", "INVALID PHOTO", "", "", "")

  private final class CategoryBag {
    val queue: scala.collection.mutable.Queue[Photo] = scala.collection.mutable.Queue.empty
    val seen: scala.collection.mutable.Set[String] = scala.collection.mutable.Set.empty
    var lastUid: Option[String] = None
    var lastSyncMillis: Long = 0L
  }

  private val bags: scala.collection.mutable.Map[String, CategoryBag] = scala.collection.mutable.Map.empty

  @cask.get(s"$basePath")
  def index(album: Option[String] = None, albums: Option[String] = None) = {
    cask.Response(
      doctype("html")(
        html(
          head(
            tag("title")(s"Photoprism Slideshow"),
            tag("style")(raw(s"""
              body, html {
                margin: 0;
                padding: 0;
                height: 100%;
                overflow: hidden;
              }         
              #photo {
                background-color: grey;
                background-position: center center;
                background-repeat: no-repeat;
                height: 100%;
                background-size: cover;
              }  
              #box {
                position: absolute;
                bottom: 10px;
                left: 150px;
                right: 0;
                color: white;
                padding: 1em;
                font-family: sans-serif;
                z-index: 1000;
              }   
              """)),
            meta(name:="viewport", content:="width=device-width, initial-scale=1")
          ),
          body(
            div(id:="photo")(
              div(id:="box")(
                h1(id:="title","test"),
                p(id:="ts","test")
              )
            ),
            tag("script")(raw(s"""
              var activeJsonXhr = null;
              var activeImgXhr = null;
              var currentObjectUrl = null;

              function getAlbum() {
                try {
                  var p = new URLSearchParams(location.search);
                  var a = p.get('albums') || p.get('album');
                  if (a) return a;
                } catch(e) {}
                var hash = location.hash.substr(1);
                if (hash) return hash;
                return '';
              }

              function applyPhoto(data, srcUrl, isObjectUrl) {
                var img = new Image();
                img.onload = function() {
                  document.getElementById('title').innerText = data.title;
                  document.getElementsByTagName('title')[0].innerText = data.title;
                  document.getElementById('ts').innerText = data.taken_at;
                  document.getElementById('photo').style.backgroundImage = 'url("' + srcUrl + '")';
                  if (img.naturalWidth >= img.naturalHeight) {
                    document.getElementById('photo').style.backgroundSize = '100% auto';
                  } else {
                    document.getElementById('photo').style.backgroundSize = 'auto 100%';
                  }
                  if (currentObjectUrl && currentObjectUrl !== srcUrl) {
                    URL.revokeObjectURL(currentObjectUrl);
                  }
                  currentObjectUrl = isObjectUrl ? srcUrl : null;
                };
                img.onerror = function() {
                  if (isObjectUrl) {
                    URL.revokeObjectURL(srcUrl);
                  }
                };
                img.src = srcUrl;
              }

              function refreshImage() {
                var album = getAlbum();
                if (!album) return;
                if (activeJsonXhr) {
                  try { activeJsonXhr.abort(); } catch(e) {}
                  activeJsonXhr = null;
                }
                if (activeImgXhr) {
                  try { activeImgXhr.abort(); } catch(e) {}
                  activeImgXhr = null;
                }

                var xhr = new XMLHttpRequest();
                activeJsonXhr = xhr;
                xhr.open('GET', '${cleanBasePath}/photo/random/' + album, true);
                xhr.timeout = 15000;
                xhr.ontimeout = function() {
                  console.log('Metadata request timed out');
                  if (activeJsonXhr === xhr) activeJsonXhr = null;
                };
                xhr.onerror = function() {
                  if (activeJsonXhr === xhr) activeJsonXhr = null;
                };
                xhr.onreadystatechange = function() {
                  if (xhr.readyState !== 4) return;
                  if (activeJsonXhr === xhr) activeJsonXhr = null;
                  if (xhr.status !== 200) {
                    if (xhr.status !== 0) console.log('Error: ' + xhr.status);
                    return;
                  }
                  try {
                    var data = JSON.parse(xhr.responseText);
                    if (!data.photo || data.title === 'INVALID PHOTO') return;

                    if (window.URL && URL.createObjectURL) {
                      var imgXhr = new XMLHttpRequest();
                      activeImgXhr = imgXhr;
                      imgXhr.open('GET', data.photo, true);
                      imgXhr.responseType = 'blob';
                      imgXhr.timeout = 25000;
                      imgXhr.ontimeout = function() {
                        console.log('Image download timed out');
                        if (activeImgXhr === imgXhr) activeImgXhr = null;
                      };
                      imgXhr.onerror = function() {
                        if (activeImgXhr === imgXhr) activeImgXhr = null;
                      };
                      imgXhr.onload = function() {
                        if (activeImgXhr === imgXhr) activeImgXhr = null;
                        if (imgXhr.status === 200 && imgXhr.response) {
                          var objUrl = URL.createObjectURL(imgXhr.response);
                          applyPhoto(data, objUrl, true);
                        }
                      };
                      imgXhr.send();
                    } else {
                      applyPhoto(data, data.photo, false);
                    }
                  } catch(e) {
                    console.log('Parse error: ' + e);
                  }
                };
                xhr.send();
              }

              window.addEventListener('hashchange', refreshImage);
              window.addEventListener('load', function() {
                refreshImage();
                setInterval(refreshImage, ${interval} * 1000);
              });
            """))
          )
        )
      ),
      headers = Seq(
        "Content-Type" -> "text/html; charset=UTF-8",
        "Cache-Control" -> "no-cache"
      )
    )
  }

  

  private def fetchMatchingPhotos(categoriesList: List[String]): List[Photo] = {
    // Ugly hack for IN condition
    val input = (0 to 6).map(i => categoriesList.lift(i).getOrElse("TO_BE_IGNORED"))

    ds.run:
      sql"""
          select p.photo_uid as uid, p.photo_title as title, p.photo_type, f.file_hash, p.taken_at
          from photos p
          INNER JOIN files f ON f.photo_uid = p.photo_uid AND f.file_primary = 1
          WHERE p.photo_type IN ('image', 'live', 'raw')
          AND p.deleted_at IS NULL
          AND p.photo_private = 0
          AND f.deleted_at IS NULL
          AND f.file_missing = 0
          AND (
            p.photo_favorite = 1
            OR EXISTS (
              SELECT 1
              FROM photos_albums pa
              INNER JOIN albums a ON a.album_uid = pa.album_uid
              WHERE pa.photo_uid = p.photo_uid
              AND COALESCE(pa.hidden, 0) = 0
              AND COALESCE(pa.missing, 0) = 0
              AND a.album_type = 'album'
              AND a.deleted_at IS NULL
              AND COALESCE(a.album_private, 0) = 0
              AND a.album_category IN (${input(0)}, ${input(1)}, ${input(2)}, ${input(3)}, ${input(4)}, ${input(5)}, ${input(6)})
            )
          )""".read[Photo].toList
  }

  private def fetchRandomPhoto(categories: String): Photo = {
    val categoriesList = categories.split(",").map(_.trim).filter(_.nonEmpty).distinct.toList
    val key = categoriesList.sorted.mkString(",")
    val bag = bags.synchronized {
      bags.getOrElseUpdate(key, new CategoryBag)
    }

    bag.synchronized {
      val now = System.currentTimeMillis()
      val needsSync = bag.queue.isEmpty || (now - bag.lastSyncMillis) >= refreshIntervalMs
      if (needsSync) {
        try {
          val allPhotos = fetchMatchingPhotos(categoriesList)
          bag.lastSyncMillis = now
          if (allPhotos.isEmpty) {
            bag.queue.clear()
            bag.seen.clear()
          } else {
            val validUids = allPhotos.iterator.map(_.uid).toSet
            bag.seen.filterInPlace(validUids.contains)
            val unseen = allPhotos.filterNot(p => bag.seen.contains(p.uid))
            val nextBatch =
              if (unseen.nonEmpty) {
                scala.util.Random.shuffle(unseen)
              } else {
                bag.seen.clear()
                val shuffled = scala.util.Random.shuffle(allPhotos)
                if (shuffled.size > 1 && bag.lastUid.contains(shuffled.head.uid))
                  shuffled.tail :+ shuffled.head
                else
                  shuffled
              }
            bag.queue.clear()
            bag.queue.enqueueAll(nextBatch)
          }
        } catch {
          case e: Exception if bag.queue.nonEmpty =>
            Console.err.println(s"Failed to refresh photo bag for '$key', serving cached queue: ${e.getMessage}")
        }
      }

      if (bag.queue.isEmpty) {
        InvalidPhoto
      } else {
        val photo = bag.queue.dequeue()
        bag.seen += photo.uid
        bag.lastUid = Some(photo.uid)
        photo
      }
    }
  }

  @cask.get(s"$basePath/photo/random/:categories")
  def randomPhoto(categories: String) = {
    val photo = fetchRandomPhoto(categories)
    val payload = ujson.Obj(
      "photo" -> s"${photoprismUrl}/api/v1/t/${photo.fileHash}/slideshow/fit_1920/",
      "title" -> photo.title,
      "taken_at" -> photo.takenAt
    )
    cask.Response(
      ujson.write(payload),
      headers = Seq(
        "Content-Type" -> "application/json; charset=UTF-8",
        "Cache-Control" -> "no-store, no-cache, must-revalidate"
      )
    )
  }

  @cask.get(s"$basePath/random/:categories")
  def random(categories: String) = {
    val photo = fetchRandomPhoto(categories)
    cask.Response(
      doctype("html")(
        html(
          head(
            tag("title")(s"${photo.title} - Photoprism Slideshow"),
            tag("style")(raw(s"""
              body {
                margin: 0;
                padding: 0;
                background: url("${photoprismUrl}/api/v1/t/${photo.fileHash}/slideshow/fit_1920/") no-repeat top center fixed grey;
                background-size: contain;
              }           
              #title {
                position: absolute;
                bottom: 0;
                left: 0;
                right: 0;
                color: white;
                padding: 1em;
                font-family: sans-serif;
              }   
              """)),
            meta(name:="viewport", content:="width=device-width, initial-scale=1"),
            meta(name:="redirect", content:=s"${interval}; url=${basePath}/random/${categories}", httpEquiv:="refresh"),
          ),
          body(
            div(id:="title")(
              h1(photo.title),
              p(photo.takenAt)
            )
          )
        )
      ),
      headers = Seq("Content-Type" -> "text/html; charset=UTF-8")
    )
  }

  override def debugMode = true

  override def host = "0.0.0.0"

  override def port = scala.util.Properties.envOrElse("SERVER_PORT", "8080").toInt

  override def log = cask.util.Logger.Console()

  initialize()

}
