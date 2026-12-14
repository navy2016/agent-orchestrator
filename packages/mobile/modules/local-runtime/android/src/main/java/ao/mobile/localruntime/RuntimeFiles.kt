package ao.mobile.localruntime

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.tukaani.xz.XZInputStream
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.GZIPInputStream

internal object RuntimeFiles {
  fun extract(archive: File, destination: File, strip: Int = 0) {
    destination.mkdirs()
    val root = destination.canonicalFile.toPath()
    var bytes = 0L
    var count = 0
    archive.inputStream().buffered().use { input ->
      val unpacked = if (archive.name.endsWith(".xz")) XZInputStream(input) else GZIPInputStream(input)
      TarArchiveInputStream(unpacked).use { tar ->
        while (true) {
          if (Thread.currentThread().isInterrupted) throw InterruptedException("Installation cancelled.")
          val entry = tar.nextEntry ?: break
          if (++count > 200_000) error("The runtime archive contains too many files.")
          val parts = entry.name.split('/').filter { it.isNotEmpty() && it != "." }
          if (entry.name.startsWith('/') || parts.any { it == ".." }) error("The runtime archive contains an invalid path.")
          if (parts.size <= strip) continue
          val target = root.resolve(parts.drop(strip).joinToString("/"))
          if (!target.toFile().canonicalFile.toPath().startsWith(root)) error("The runtime archive escapes its installation directory.")
          Files.createDirectories(target.parent)
          when {
            entry.isDirectory -> Files.createDirectories(target)
            entry.isSymbolicLink -> {
              Files.deleteIfExists(target)
              Os.symlink(entry.linkName, target.toString())
            }
            entry.isLink -> {
              val source = root.resolve(entry.linkName.removePrefix("./")).toFile().canonicalFile.toPath()
              if (!source.startsWith(root) || !Files.isRegularFile(source)) error("The runtime archive contains an invalid hard link.")
              Files.copy(source, target)
            }
            entry.isFile -> {
              Files.newOutputStream(target).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                  if (Thread.currentThread().isInterrupted) throw InterruptedException("Installation cancelled.")
                  val read = tar.read(buffer)
                  if (read < 0) break
                  bytes += read
                  if (bytes > 3L * 1024 * 1024 * 1024) error("The extracted runtime exceeds its size limit.")
                  output.write(buffer, 0, read)
                }
              }
              Os.chmod(target.toString(), entry.mode and 0x1ff)
            }
          }
        }
      }
    }
  }

  fun deleteTree(directory: File) {
    val root = directory.toPath()
    if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    val mountPrefix = directory.canonicalPath.trimEnd('/') + "/"
    if (File("/proc/self/mountinfo").useLines { lines -> lines.any { line ->
      val mount = line.split(' ').getOrNull(4).orEmpty()
      mount == mountPrefix.trimEnd('/') || mount.startsWith(mountPrefix)
    } }) error("Unmount filesystems inside Ubuntu before removing it.")
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
      override fun preVisitDirectory(dir: Path, attributes: BasicFileAttributes): FileVisitResult {
        Os.chmod(dir.toString(), 0x1c0)
        return FileVisitResult.CONTINUE
      }

      override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
        Files.delete(file)
        return FileVisitResult.CONTINUE
      }

      override fun postVisitDirectory(dir: Path, exception: java.io.IOException?): FileVisitResult {
        if (exception != null) throw exception
        Files.delete(dir)
        return FileVisitResult.CONTINUE
      }
    })
  }
}
