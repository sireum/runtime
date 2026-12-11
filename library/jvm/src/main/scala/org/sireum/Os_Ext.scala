/*
 Copyright (c) 2017-2026,Robby, Kansas State University
 All rights reserved.

 Redistribution and use in source and binary forms, with or without
 modification, are permitted provided that the following conditions are met:

 1. Redistributions of source code must retain the above copyright notice, this
    list of conditions and the following disclaimer.
 2. Redistributions in binary form must reproduce the above copyright notice,
    this list of conditions and the following disclaimer in the documentation
    and/or other materials provided with the distribution.

 THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package org.sireum

import java.io.{PrintWriter, BufferedInputStream => BIS, BufferedOutputStream => BOS, File => JFile, FileInputStream => FIS, FileOutputStream => FOS, FileReader => FR, InputStreamReader => ISR, OutputStreamWriter => OSW}
import java.nio.{ByteBuffer => BB}
import java.nio.charset.{StandardCharsets => SC}
import java.nio.file.{AtomicMoveNotSupportedException, FileAlreadyExistsException, Files => JFiles, LinkOption => LO, Path => JPath, Paths => JPaths, StandardCopyOption => SCO, StandardOpenOption => SOO}
import java.util.concurrent.{TimeUnit => TU}
import java.util.zip.{ZipEntry => ZE, ZipInputStream => ZIS, ZipOutputStream => ZOS}
import com.zaxxer.nuprocess._
import org.apache.commons.compress.archivers.tar.{TarArchiveEntry, TarArchiveInputStream}
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.sireum.$internal.CollectionCompat.Converters._
import org.sireum.$internal.RuntimeConsole
import org.sireum.$internal.RuntimeEnv
import org.sireum.message.{FlatPos, Position}
import os.SubProcess

import java.nio.file.attribute.PosixFilePermission

object Os_Ext {

  {
    java.util.logging.LogManager.getLogManager.reset()
    System.setProperty("jna.nosys", "true")
    System.setProperty("java.net.useSystemProxies", "true")
  }

  lazy val buffSize: scala.Int = {
    var bufferProp = System.getenv("SIREUM_OS_IOBUFFER")
    if (bufferProp != null) bufferProp.toInt
    else {
      bufferProp = System.getProperty("org.sireum.os.iobuffer")
      if (bufferProp != null) bufferProp.toInt else 1024 * 1024
    }
  }

  val fileSep: String = java.io.File.separator

  val lineSep: String = System.lineSeparator

  val pathSep: String = java.io.File.pathSeparator

  val pathSepChar: C = java.io.File.pathSeparatorChar

  lazy val cwd: String = canon(System.getProperty("user.dir"))

  var isNative: B = NativeUtil.isNative

  lazy val roots: ISZ[String] = ISZ((for (f <- java.io.File.listRoots) yield String(f.getCanonicalPath)).toIndexedSeq: _*)

  lazy val downloadCommands: ISZ[ISZ[String]] = {
    var r = ISZ[ISZ[String]]()
    if (proc"curl --version".run().ok) {
      r = r :+ ISZ("curl", "-c", "/dev/null", "--connect-timeout", "30", "--max-time", "600", "-JLso")
      r = r :+ ISZ("curl", "-c", "/dev/null", "--connect-timeout", "30", "--max-time", "600", "-JLkso")
    }
    if (proc"wget --version".run().ok) {
      // bounded like curl's above: wget's defaults (20 tries, a 15-minute read timeout) can hang
      // for a very long time on an unreachable host before the next way is tried.  Short
      // options: BusyBox wget always parses -T and -t (it ignores -t), not --timeout/--tries
      r = r :+ ISZ("wget", "-T", "30", "-t", "2", "-qO")
      r = r :+ ISZ("wget", "-T", "30", "-t", "2", "--no-check-certificate", "-qO")
    }
    r
  }

  lazy val _osKind: Os.Kind.Type = {
    val r = if (scala.util.Properties.isMac) Os.Kind.Mac
    else if (scala.util.Properties.isLinux)
      if (prop("os.arch") == string"aarch64") Os.Kind.LinuxArm
      else Os.Kind.Linux
    else if (scala.util.Properties.isWin) Os.Kind.Win
    else Os.Kind.Unsupported
    r
  }

  def osKind: Z = _osKind.ordinal

  lazy val numOfProcessors: Z = Runtime.getRuntime.availableProcessors

  lazy val maxMemory: Z = Runtime.getRuntime.maxMemory

  lazy val p7zzOpt: Option[Os.Path] = Os.sireumHomeOpt match {
    case Some(dir) =>
      val p7zz: String = if (_osKind == Os.Kind.Win) "7zz.com" else "7zz"
      val p = dir / "bin" / p7zz
      if (p.exists) {
        if (_osKind == Os.Kind.Win || _osKind == Os.Kind.Mac) {
          Some(p)
        } else {
          if (Os.proc(ISZ[String]("bash", "-c", s"$p7zz -h")).run().ok) Some(p) else None()
        }
      } else {
        None()
      }
    case _ => None()
  }

  lazy val p7zzWasmOpt: scala.Option[P7zzWasmServer] = Os.sireumHomeOpt match {
    case Some(dir) =>
      val wasmFile = dir / "lib" / "7zz_server.wasm"
      if (WasmServer.hasJvmci && wasmFile.exists) {
        val server = new P7zzWasmServer(JFiles.readAllBytes(toNIO(wasmFile.string)))
        server.start()
        scala.Some(server)
      } else scala.None
    case _ => scala.None
  }

  def p7zzWasmAvailable: Boolean = p7zzWasmOpt.isDefined

  def p7zzArchive(workDir: String, archive: String, files: ISZ[String], recursive: B): (Z, Z, String, String) = {
    val server = p7zzWasmOpt.get
    val wd = JPaths.get(workDir.value).toAbsolutePath
    val args = new scala.collection.mutable.ArrayBuffer[Predef.String]()
    args += "7zz"
    args += "a"
    if (recursive) args += "-r"
    args += JPaths.get(archive.value).toAbsolutePath.toString
    for (f <- files.elements) args += f.value
    val (exitCode, stdout, stderr) = server.run(wd, args.toSeq)
    (Z(exitCode), Z(0), String(stdout), String(stderr))
  }

  def p7zzExtract(targetDir: String, archive: String): (Z, Z, String, String) = {
    val server = p7zzWasmOpt.get
    val archiveAbsolute = JPaths.get(archive.value).toAbsolutePath.toString
    val targetAbsolute = JPaths.get(targetDir.value).toAbsolutePath.toString
    val args = scala.Seq("7zz", "x", "-y", s"-o$targetAbsolute", archiveAbsolute)
    val wd = JPaths.get(targetDir.value).toAbsolutePath
    val (exitCode, stdout, stderr) = server.run(wd, args)
    (Z(exitCode), Z(0), String(stdout), String(stderr))
  }

  def p7zzDelete(workDir: String, archive: String, entries: ISZ[String]): (Z, Z, String, String) = {
    val server = p7zzWasmOpt.get
    val wd = JPaths.get(workDir.value).toAbsolutePath
    val args = new scala.collection.mutable.ArrayBuffer[Predef.String]()
    args += "7zz"
    args += "d"
    args += JPaths.get(archive.value).toAbsolutePath.toString
    for (e <- entries.elements) args += e.value
    val (exitCode, stdout, stderr) = server.run(wd, args.toSeq)
    (Z(exitCode), Z(0), String(stdout), String(stderr))
  }

  private lazy val permissions: Array[PosixFilePermission] = Array(
    PosixFilePermission.OTHERS_EXECUTE,
    PosixFilePermission.OTHERS_WRITE,
    PosixFilePermission.OTHERS_READ,
    PosixFilePermission.GROUP_EXECUTE,
    PosixFilePermission.GROUP_WRITE,
    PosixFilePermission.GROUP_READ,
    PosixFilePermission.OWNER_EXECUTE,
    PosixFilePermission.OWNER_WRITE,
    PosixFilePermission.OWNER_READ
  )

  private lazy val hasTar: B = proc"tar --version".run().ok

  def currentTimeMicros: Z = System.nanoTime() / 1000L

  def totalMemory: Z = Runtime.getRuntime.totalMemory

  def freeMemory: Z = Runtime.getRuntime.freeMemory

  def abs(path: String): String = toIO(path).getAbsolutePath

  def canon(path: String): String = toIO(path).getCanonicalPath

  def cliArgs: ISZ[String] = App.args

  def chmod(path: String, mask: String, all: B): Unit = {
    if (_osKind == Os.Kind.Win) return
    val p = path.value.replace(' ', '␣')
    if (all) proc"""sh -c chmod␣-fR␣$mask␣"$p"""".run()
    else proc"""sh -c chmod␣$mask␣"$p"""".run()
  }

  def copy(path: String, target: String, over: B): Unit = {
    val p = path.value.replace(' ', '␣')
    val t = target.value.replace(' ', '␣')
    if (over) {
      removeAll(target)
      mkdir(parent(target), T)
    }
    if (isDir(path)) {
      if (Os.isWin) {
        val r = proc"robocopy.exe /MIR $p $t".run()
        if (r.exitCode > 7) halt(s"Failed to copy $path to $target")
      }
      else proc"""sh -c cp␣-a␣"$p"␣"$t"""".runCheck()
    } else JFiles.copy(toNIO(path), toNIO(target), SCO.COPY_ATTRIBUTES)
  }

  def detectSireumHome: Option[Os.Path] = try {
    val cs = getClass.getProtectionDomain.getCodeSource
    var path =
      if (cs != null) Os.uriToPath(cs.getLocation.toURI.toASCIIString).up
      else Os.slashDir.up
    if (path.name.value == "bin") path = path.up
    if ((path / "bin" / "sireum.jar").exists) Some(path.canon) else None()
  } catch {
    case _: Throwable => None()
  }

  def download(path: String, url: String): B = {
    def nativ(): B = {
      for (downloadCommand <- downloadCommands) {
        removeAll(path)
        if (Os.proc(downloadCommand :+ path :+ url).run().ok) {
          return T
        }
      }
      if (Os.isWin) {
        val p = path.value.replace(' ', '␣')
        if (proc"""powershell.exe -Command Invoke-WebRequest -Uri "$url" -OutFile "$p"""".run().ok) {
          return T
        }
      }
      return F
    }
    def jvm(): Unit = {
      removeAll(path)
      val cookieManager = new java.net.CookieManager()
      val default = java.net.CookieHandler.getDefault
      java.net.CookieHandler.setDefault(cookieManager)

      def fetch(loc: Predef.String): java.net.HttpURLConnection = {
        val c = new java.net.URI(loc).toURL.openConnection().asInstanceOf[java.net.HttpURLConnection]
        c.setConnectTimeout(30000)
        c.setReadTimeout(600000)
        c.setInstanceFollowRedirects(false)
        c.setUseCaches(false)
        val responseCode = c.getResponseCode
        if (301 <= responseCode && responseCode <= 303 || responseCode == 307 || responseCode == 308) {
          var newLoc = c.getHeaderField("Location")
          if (newLoc.startsWith("/")) {
            val locUrl = new java.net.URI(loc).toURL
            newLoc = s"${locUrl.getProtocol}://${locUrl.getHost}$newLoc"
          }
          fetch(newLoc)
        } else c
      }

      val c = fetch(url.value)
      val in = c.getInputStream
      try JFiles.copy(in, toNIO(path)) finally {
        in.close()
        java.net.CookieHandler.setDefault(default)
      }
    }
    if (!nativ()) {
      try {
        jvm()
        T
      } catch {
        case _: Throwable =>
          removeAll(path)
          F
      }
    } else {
      T
    }
  }

  def env(name: String): String = {
    RuntimeEnv.env(name.value)
  }

  def envs: ISZ[(String, String)] = {
    RuntimeEnv.envs()
  }

  def exists(path: String): B = JFiles.exists(toNIO(path), LO.NOFOLLOW_LINKS)

  def exit(code: Z): Unit = System.exit(code.toInt)

  def isAbs(path: String): B = toIO(path).isAbsolute

  def isDir(path: String): B = toIO(path).isDirectory

  def isFile(path: String): B = toIO(path).isFile

  def isSymLink(path: String): B = JFiles.isSymbolicLink(toNIO(path))

  def isExecutable(path: String): B = toIO(path).canExecute

  def isReadable(path: String): B = toIO(path).canRead

  def isWritable(path: String): B = toIO(path).canWrite

  def kind(path: String): Z = {
    val p = toNIO(path)
    val r = if (JFiles.isSymbolicLink(p)) Os.Path.Kind.SymLink
    else if (JFiles.isDirectory(p)) Os.Path.Kind.Dir
    else if (JFiles.isRegularFile(p)) Os.Path.Kind.File
    else Os.Path.Kind.Other
    r.ordinal
  }

  def lastModified(path: String): Z = toIO(path).lastModified

  def length(path: String): Z = toIO(path).length

  def list(path: String): ISZ[String] = ISZ(scala.Option(toIO(path).list).getOrElse(Array()).sorted.toIndexedSeq.map(String(_)): _*)

  def mergeFrom(path: String, sources: ISZ[String]): Unit = {
    copy(sources(0), path, T)
    val outOs = new FOS(toIO(path), writeAppend(path, Os.Path.WriteMode.Append))
    try {
      val buffer = new Array[Byte](1000000)
      for (i <- 1 until sources.length) {
        val p = sources(i)
        val is = new FIS(toIO(p))
        try {
          var n = is.read(buffer)
          while (n > 0) {
            outOs.write(buffer, 0, n)
            n = is.read(buffer)
          }
        } finally is.close()
      }
    } finally {
      outOs.flush()
      outOs.close()
    }
  }

  def md5(path: String): String = digest(path, "MD5", 0)

  def move(path: String, target: String, over: B): Unit = {
    val p = toNIO(path)
    val t = toNIO(target)
    try {
      if (over) {
        if (t.toFile.exists()) {
          removeAll(target)
          mkdir(parent(target), T)
        }
      }
      JFiles.move(p, t, SCO.ATOMIC_MOVE)
    } catch {
      case _: AtomicMoveNotSupportedException =>
        try {
          if (Os.isWin) {
            JFiles.move(p, t)
          } else {
            JFiles.move(p, t, SCO.COPY_ATTRIBUTES)
          }
        } catch {
          case _: Exception =>
            copy(path, target, F)
            removeAll(path)
        }
    }
  }

  def mkdir(path: String, all: B): Unit = {
    val p = toNIO(path)
    if (JFiles.isRegularFile(p)) {
      halt(s"Cannot create a directory on existing an existing file $path")
    }
    if (JFiles.exists(p)) return
    if (all) JFiles.createDirectories(p)
    else JFiles.createDirectory(p)
  }

  def mklink(path: String, target: String): Unit = {
    removeAll(path)
    val f = toIO(path)
    val fParent = f.getParent
    if (Os.isWin) {
      val mklinkOption: String = if (isDir(target)) "/J " else ""
      val rel = relativize(fParent, target)
      val bat = Os.path(fParent) / ".symlink.bat"
      bat.writeOver(s"mklink $mklinkOption${f.getName} $rel")
      if (!proc"cmd /C ${bat.name}".at(bat.up).run().ok) {
        copy(target, path, T)
      }
      bat.removeOnExit()
    } else {
      JFiles.createSymbolicLink(toNIO(path), toNIO(relativize(fParent, target)))
    }
  }
  def name(path: String): String = toIO(path).getName

  @pure def norm(path: String): String = toIO(path).getPath

  def prop(name: String): String = {
    val r = System.getProperty(name.value)
    return if (r != null) r else ""
  }

  def props: ISZ[(String, String)] = {
    var r = ISZ[(String, String)]()
    for ((k, v) <- System.getProperties.asScala) {
      r = r :+ ((String(k), String(v)))
    }
    return r
  }

  def properties(path: String): ISZ[(String, String)] = {
    val p = new java.util.Properties()
    val reader = new FR(toIO(path))
    try p.load(reader)
    finally reader.close()
    var r = ISZ[(String, String)]()
    for (k <- p.stringPropertyNames.asScala) {
      r = r :+ ((String(k), String(p.getProperty(k))))
    }
    r
  }

  def readSymLink(path: String): Option[String] = {
    try {
      var p = JFiles.readSymbolicLink(toNIO(path)).toFile
      if (p.exists()) {
        return Some(p.getCanonicalPath)
      }
      p = toNIO(path).toRealPath().toFile
      if (p.exists()) {
        return Some(p.getCanonicalPath)
      }
    }
    catch {
      case _: Throwable =>
    }
    return None()
  }

  def relativize(path: String, other: String): String = {
    val p = toIO(path).getCanonicalFile
    val o = toIO(other).getCanonicalFile
    try p.toPath.relativize(o.toPath).toString catch {
      case _: IllegalArgumentException => o.getCanonicalPath
    }
  }

  def read(path: String): String = new Predef.String(JFiles.readAllBytes(toNIO(path)), SC.UTF_8)

  def readLines(path: String): ISZ[String] =
    ISZ(JFiles.readAllLines(toNIO(path), SC.UTF_8).asScala.toIndexedSeq.map(String.apply): _*)

  def readU8s(path: String): ISZ[U8] = {
    val data = JFiles.readAllBytes(toNIO(path))
    new IS[Z, U8](Z, data, data.length, U8.Boxer)
  }

  def readU8ms(path: String): MSZ[U8] = {
    val data = JFiles.readAllBytes(toNIO(path))
    new MS[Z, U8](Z, data, data.length, U8.Boxer)
  }

  def readLineStream(p: String): Os.Path.Jen[String] =
    new Os.Path.Jen[String] {
      override def path: Os.Path = Os.Path.Impl(p)

      override def generate(f: String => Jen.Action): Jen.Action = {
        val stream = JFiles.lines(toNIO(p), SC.UTF_8)
        var last = Jen.Continue
        try {
          for (e <- stream.iterator.asScala) {
            last = f(e)
            if (!last) {
              return Jen.End
            }
          }
        } finally stream.close()
        return last
      }
    }

  def readU8Stream(p: String): Os.Path.Jen[U8] =
    new Os.Path.Jen[U8] {
      override def path: Os.Path = Os.Path.Impl(p)

      override def generate(f: U8 => Jen.Action): Jen.Action = {
        val is = new BIS(JFiles.newInputStream(toNIO(p)), buffSize)
        try {
          var last = Jen.Continue
          var b = is.read()
          while (b != -1) {
            last = f(U8(b))
            if (!last) {
              return Jen.End
            }
            b = is.read()
          }
          return last
        } finally is.close()
      }
    }

  def readCStream(p: String): Os.Path.Jen[C] =
    new Os.Path.Jen[C] {
      override def path: Os.Path = Os.Path.Impl(p)

      override def generate(f: C => Jen.Action): Jen.Action = {
        val fr = new CodepointStream(new ISR(new BIS(JFiles.newInputStream(toNIO(p)), buffSize), SC.UTF_8))
        try {
          var last = Jen.Continue
          var c = fr.read()
          while (c != -1) {
            last = f(C(c))
            if (!last) {
              return Jen.End
            }
            c = fr.read()
          }
          return last
        } finally fr.close()
      }
    }

  def readLineMStream(p: String): Os.Path.MJen[String] = {
    final class G extends Os.Path.MJen[String] {
      private var isClonable: scala.Boolean = true
      private var isOwned: scala.Boolean = false

      override def $clonable: Boolean = isClonable

      override def $clonable_=(b: Boolean): this.type = {
        isClonable = false
        this
      }

      override def $owned: scala.Boolean = isOwned

      override def $owned_=(b: scala.Boolean): this.type = {
        isOwned = b
        this
      }

      def $clone: G = new G

      override def path: Os.Path = Os.Path.Impl(p)

      override def generate(f: String => Jen.Action): Jen.Action = {
        val stream = JFiles.lines(toNIO(p), SC.UTF_8)
        var last = Jen.Continue
        try {
          for (e <- stream.iterator.asScala) {
            last = f(e)
            if (!last) {
              return Jen.End
            }
          }
        } finally stream.close()
        return last
      }
    }
    new G
  }

  def readU8MStream(p: String): Os.Path.MJen[U8] = {
    final class G extends Os.Path.MJen[U8] {
      private var isClonable: scala.Boolean = true
      private var isOwned: scala.Boolean = false

      override def $clonable: Boolean = isClonable

      override def $clonable_=(b: Boolean): this.type = {
        isClonable = false
        this
      }

      override def $owned: scala.Boolean = isOwned

      override def $owned_=(b: scala.Boolean): this.type = {
        isOwned = b
        this
      }

      def $clone: G = new G

      override def path: Os.Path = Os.Path.Impl(p)

      override def generate(f: U8 => Jen.Action): Jen.Action = {
        val is = new BIS(JFiles.newInputStream(toNIO(p)), buffSize)
        try {
          var last = Jen.Continue
          var b = is.read()
          while (b != -1) {
            last = f(U8(b))
            if (!last) {
              return Jen.End
            }
            b = is.read()
          }
          return last
        } finally is.close()
      }
    }
    new G
  }

  def readIndexableCPath(path: String): Indexable.Pos[C] with AutoCloseable = readIndexableC(Some(toUri(path)), new FR(path.value))

  def readIndexableCUrl(url: String): Indexable.Pos[C] with AutoCloseable = readIndexableC(Some(url), new ISR(new java.net.URI(url.value).toURL.openStream()))

  def readIndexableC(uriOpt: Option[String], reader: java.io.Reader): Indexable.Pos[C] with AutoCloseable = new Indexable.Pos[C] with AutoCloseable {
    import org.sireum.U32._
    import org.sireum.U64._

    val buffer: scala.collection.mutable.ArrayBuffer[C] = scala.collection.mutable.ArrayBuffer.empty
    var lineOffsets: ISZ[U32] = ISZ(u32"0")
    var done: Boolean = false
    val cpr: CodepointStream = new CodepointStream(reader)

    override def posOpt(offset: Z, length: Z): Option[Position] = {
      val i = offset + length - 1
      assert(has(offset + length - 1), s"Index out of bounds: $i")
      val docInfo = message.DocInfo(uriOpt, lineOffsets)
      val lc1 = docInfo.lineColumn((conversions.Z.toU64(offset) << u64"32") | conversions.Z.toU64(length))
      val lc2 = docInfo.lineColumn((conversions.Z.toU64(offset + length - 1) << u64"32") | conversions.Z.toU64(1))
      return Some(FlatPos(
        uriOpt = uriOpt,
        beginLine32 = conversions.U64.toU32(lc1 >> u64"32"),
        beginColumn32 = conversions.U64.toU32(lc1 & u64"0xFFFFFFFF"),
        endLine32 = conversions.U64.toU32(lc2 >> u64"32"),
        endColumn32 = conversions.U64.toU32(lc2 & u64"0xFFFFFFFF"),
        offset32 = conversions.Z.toU32(offset),
        length32 = conversions.Z.toU32(length)
      ))
    }

    override def at(i: Z): C = {
      assert(has(i), s"Index out of bounds: $i")
      buffer(i.toInt)
    }

    override def has(i: Z): B = {
      while (!done && i >= buffer.size) {
        val cp = cpr.read()
        if (cp < 0) {
          done = true
          cpr.close()
        } else {
          buffer.addOne(C(cp))
          if (cp == '\n') {
            lineOffsets = lineOffsets :+ conversions.Z.toU32(i + 1)
          }
        }
      }
      return i < buffer.size
    }

    override def toString: Predef.String = s"Indexable.Pos[C](${uriOpt.get})"

    override def string: String = toString

    override def close(): Unit = {
      done = true
      cpr.close()
    }
  }

  def readCMStream(p: String): Os.Path.MJen[C] = {
    final class G extends Os.Path.MJen[C] {
      private var isClonable: scala.Boolean = true
      private var isOwned: scala.Boolean = false

      override def $clonable: Boolean = isClonable

      override def $clonable_=(b: Boolean): this.type = {
        isClonable = false
        this
      }

      override def $owned: scala.Boolean = isOwned

      override def $owned_=(b: scala.Boolean): this.type = {
        isOwned = b
        this
      }

      def $clone: G = new G

      override def path: Os.Path = Os.Path.Impl(p)

      override def generate(f: C => Jen.Action): Jen.Action = {
        val fr = new CodepointStream(new ISR(new BIS(JFiles.newInputStream(toNIO(p)), buffSize), SC.UTF_8))
        try {
          var last = Jen.Continue
          var c = fr.read()
          while (c != -1) {
            last = f(C(c))
            if (!last) {
              return Jen.End
            }
            c = fr.read()
          }
          return last
        } finally fr.close()
      }
    }
    new G
  }

  def remove(path: String): Unit = {
    JFiles.delete(toNIO(path))
  }

  def removeAll(path: String): Unit = if (exists(path)) {
    val p = path.value.replace(' ', '␣')
    if (isDir(path)) {
      _osKind match {
        case Os.Kind.Win => proc"""cmd /c RD /S /Q $p""".run()
        case _ => proc"""sh -c rm␣-fR␣"$p"""".run()
      }
    } else try {
      if (Os.isWin) {
        val f = toIO(path)
        if (!f.canWrite) try {
          f.setWritable(false)
        } catch {
          case _: Throwable =>
        }
      }
      remove(path)
    } catch {
      case _: Throwable =>
    }
  }

  def removeOnExit(path: String): Unit = {
    toIO(path).deleteOnExit()
  }

  def setLastModified(path: String, millis: Z): Unit = try toIO(path).setLastModified(millis.toLong) catch {
    case _: Throwable =>
  }

  def setExecutable(path: String, value: B): B = {
    try toIO(path).setExecutable(value.value) catch {
      case _: Throwable => F
    }
  }

  def setReadable(path: String, value: B): B = {
    try toIO(path).setReadable(value.value) catch {
      case _: Throwable => F
    }
  }

  def setWritable(path: String, value: B): B = {
    try toIO(path).setWritable(value.value) catch {
      case _: Throwable => F
    }
  }

  def sha1(path: String): String = digest(path, "SHA1", 0)

  def sha3(path: String, numOfBytes: Z): String = digest(path, "SHA3-512", numOfBytes)

  def slashDir: String = {
    try if (isNative) return parent(Class.forName("org.graalvm.nativeimage.ProcessProperties").
      getMethod("getExecutableName").invoke(null).toString)
    catch {
      case _: Throwable =>
    }
    val r = System.getenv("SLASH_DIR")
    if (r == null) {
      eprintln("Could not detect Slash directory")
      eprintln("Please run the script using the Sireum Slang runner or define SLASH_DIR env var to point to the script directory")
      System.exit(-1)
    }
    return r
  }

  def temp(prefix: String, suffix: String): String = {
    JFiles.createTempFile(prefix.value, suffix.value).toFile.getCanonicalPath
  }

  def tempDir(prefix: String): String = {
    JFiles.createTempDirectory(prefix.value).toFile.getCanonicalPath
  }

  def toUri(path: String): String = {
    toNIO(canon(path).value).toUri.toASCIIString
  }

  def fromUri(uri: String): String = {
    new java.io.File(new java.net.URI(uri.value)).getCanonicalPath
  }

  def unTarGz(path: String, target: String): Unit = {
    if (hasTar) {
      mkdir(target, T)
      proc"tar xfz ${Os.path(path)}".at(Os.path(target)).runCheck()
      return
    }
    def posixPermissionsFromMode(mode: Int): java.util.Set[PosixFilePermission] = {
      val r = new java.util.HashSet[PosixFilePermission]()
      for (i <- permissions.indices) {
        if ((mode & (1 << i)) != 0) {
          r.add(permissions(i))
        }
      }
      r
    }

    val targetPath = toNIO(target)
    val tais = new TarArchiveInputStream(
      new GzipCompressorInputStream(
        new java.io.BufferedInputStream(JFiles.newInputStream(toNIO(path)))))
    try {
      var tae: TarArchiveEntry = tais.getNextEntry
      while (tae != null) {
        val outPath = targetPath.resolve(tae.getName)
        val out = fromUri(outPath.toUri.toASCIIString).value
        if (tae.isSymbolicLink) {
          val link = (Os.path(out).up.canon / tae.getLinkName).string
          mklink(out, link)
        } else if (tae.isDirectory) {
          mkdir(out, T)
        } else {
          JFiles.copy(tais, outPath, SCO.REPLACE_EXISTING)
          if (_osKind != Os.Kind.Win) {
            JFiles.setPosixFilePermissions(outPath, posixPermissionsFromMode(tae.getMode))
          }
        }
        tae = tais.getNextEntry
      }
    } finally tais.close()
  }

  def zip(path: String, target: String): Unit = {
    p7zzWasmOpt match {
      case scala.Some(_) =>
        val (exitCode, _, _, _) = p7zzArchive(path, target, ISZ[String](String(".")), T)
        if (exitCode != Z(0)) {
          halt(s"7zz WASM archive failed with exit code $exitCode")
        }
        return
      case _ =>
    }
    p7zzOpt match {
      case Some(p) =>
        Os.proc(
            if (Os.isWin) ISZ[String]("cmd", "/C", p.name, "a", "-r", target, ".")
            else ISZ[String]("bash", "-c", s"${p.name} a -r \"$target\" .")).
          env(ISZ("PATH" ~> s"${p.up.canon}${Os.pathSep}${Os.env("PATH")}")).at(Os.path(path)).runCheck()
        return
      case _ =>
    }

    def normPath(p: String): Predef.String = if (Os.isWin) p.value.replace('\\', '/') else p.value
    val f = toNIO(target)
    val zip = new ZOS(
      if (f.toFile.exists) JFiles.newOutputStream(f, SOO.WRITE, SOO.APPEND)
      else JFiles.newOutputStream(f, SOO.WRITE, SOO.CREATE_NEW))
    try {
      for (file <- Os.Path.walk(Os.path(path), F, T, _ => T)) {
        zip.putNextEntry(new ZE(normPath(relativize(path, file.string))))
        JFiles.copy(toNIO(file.string), zip)
        zip.flush()
        zip.closeEntry()
      }
    } finally {
      zip.flush()
      zip.finish()
      zip.close()
    }
  }

  def unzip(path: String, target: String): Unit = {
    p7zzWasmOpt match {
      case scala.Some(_) =>
        mkdir(target, T)
        val (exitCode, _, _, _) = p7zzExtract(target, path)
        if (exitCode != Z(0)) {
          halt(s"7zz WASM extract failed with exit code $exitCode")
        }
        return
      case _ =>
    }
    p7zzOpt match {
      case Some(p) =>
        val t = Os.path(target)
        t.mkdirAll()
        Os.proc(
            if (Os.isWin) ISZ[String]("cmd", "/C", p.name, "x", "-aoa", path)
            else ISZ[String]("bash", "-c", s"${p.name} x -aoa \"$path\"")).
          env(ISZ("PATH" ~> s"${p.up.canon}${Os.pathSep}${Os.env("PATH")}")).at(t).runCheck()
        return
      case _ =>
    }
    val zis = new ZIS(new BIS(JFiles.newInputStream(toNIO(path)), buffSize))
    try {
      val t = toNIO(target)
      for (file <- $internal.CollectionCompat.LazyList.continually(zis.getNextEntry).takeWhile(_ != null)) {
        if (!file.isDirectory) {
          val p = t.resolve(file.getName)
          p.getParent.toFile.mkdirs()
          JFiles.copy(zis, p, SCO.REPLACE_EXISTING)
        }
      }
    } finally zis.close()
  }


  def writeAppend(path: String, mode: Os.Path.WriteMode.Type): Boolean = {
    val f = toIO(path)
    if (f.exists && mode == Os.Path.WriteMode.Regular)
      throw new FileAlreadyExistsException(s"$path already exists")
    mkdir(f.getCanonicalFile.getParent, T)
    if (mode == Os.Path.WriteMode.Append) true
    else {
      removeAll(path)
      mkdir(parent(path), T)
      false
    }
  }

  def write(path: String, content: String, mode: Os.Path.WriteMode.Type): Unit = {
    val os = new FOS(toIO(path), writeAppend(path, mode))
    val bos = new BOS(os, buffSize)
    try {
      bos.write(content.value.getBytes(SC.UTF_8))
      bos.flush()
      os.getFD.sync()
    } finally bos.close()
  }

  def writeU8s(path: String, content: ISZ[U8], offset: Z, len: Z, mode: Os.Path.WriteMode.Type): Unit = {
    val os = new FOS(toIO(path), writeAppend(path, mode))
    val bos = new BOS(os, buffSize)
    try {
      if (content.nonEmpty) bos.write(content.data.asInstanceOf[Array[Byte]], offset.toInt, len.toInt)
      bos.flush()
      os.getFD.sync()
    } finally bos.close()
  }

  def writeU8ms(path: String, content: MSZ[U8], offset: Z, len: Z, mode: Os.Path.WriteMode.Type): Unit = {
    val os = new FOS(toIO(path), writeAppend(path, mode))
    val bos = new BOS(os, buffSize)
    try {
      if (content.nonEmpty) bos.write(content.data.asInstanceOf[Array[Byte]], offset.toInt, len.toInt)
      bos.flush()
      os.getFD.sync()
    } finally bos.close()
  }

  def writeLineStream(path: String, lines: Jen[String], mode: Os.Path.WriteMode.Type): Unit = {
    val os = new FOS(toIO(path), writeAppend(path, mode))
    val bos = new BOS(os, buffSize)
    try {
      for (l <- lines) bos.write(l.value.getBytes(SC.UTF_8))
      bos.flush()
      os.getFD.sync()
    } finally bos.close()
  }

  def writeU8Stream(path: String, u8s: Jen[U8], mode: Os.Path.WriteMode.Type): Unit = {
    val os = new FOS(toIO(path), writeAppend(path, mode))
    val bos = new BOS(os, buffSize)
    try {
      for (b <- u8s) bos.write(b.value)
      bos.flush()
      os.getFD.sync()
    }
    finally bos.close()
  }

  def writeCStream(path: String, cs: Jen[C], mode: Os.Path.WriteMode.Type): Unit = {
    val fos = new FOS(toIO(path), writeAppend(path, mode))
    val os = new OSW(new BOS(fos, buffSize), SC.UTF_8)
    try {
      for (c <- cs) os.write(c.value)
      os.flush()
      fos.flush()
      fos.getFD.sync()
    } finally os.close()
  }

  def writeLineMStream(path: String, lines: MJen[String], mode: Os.Path.WriteMode.Type): Unit = {
    val os = new FOS(toIO(path), writeAppend(path, mode))
    val bos = new BOS(os, buffSize)
    try {
      for (l <- lines) bos.write(l.value.getBytes(SC.UTF_8))
      bos.flush()
      os.getFD.sync()
    } finally bos.close()
  }

  def writeU8MStream(path: String, u8s: MJen[U8], mode: Os.Path.WriteMode.Type): Unit = {
    val os = new FOS(toIO(path), writeAppend(path, mode))
    val bos = new BOS(os, buffSize)
    try {
      for (b <- u8s) bos.write(b.value)
      bos.flush()
      os.getFD.sync()
    } finally bos.close()
  }

  def writeCMStream(path: String, cs: MJen[C], mode: Os.Path.WriteMode.Type): Unit = {
    val fos = new FOS(toIO(path), writeAppend(path, mode))
    val os = new OSW(new BOS(fos, buffSize), SC.UTF_8)
    try {
      for (c <- cs) os.write(c.value)
      os.flush()
      fos.flush()
      fos.getFD.sync()
    } finally os.close()
  }

  def parent(path: String): String = {
    val p = toIO(path).getParent
    if (p == null) return toIO(abs(path)).getParent
    return p
  }

  final class ProcessOutput(po: ProcOutput, isErr: B) extends _root_.os.ProcessOutput {

    override def redirectTo: ProcessBuilder.Redirect = ProcessBuilder.Redirect.PIPE

    override def processOutput(src: => SubProcess.OutputStream): scala.Option[Runnable] = scala.Some(
      () => try {
        val buffer = new Array[Byte](8192)
        var r = 0
        while (r != -1) {
          r = src.read(buffer)
          // keep reading even if the sink fails, so the child is not left writing to a closed pipe;
          // ProcOutput records the failure, which makes the result not ok
          if (r != -1) try po.f(isErr, buffer, r) catch {
            case t: Throwable => po.fail(t)
          }
        }
      } catch {
        // a read that fails, rather than ending, leaves the output incomplete
        case t: Throwable => po.fail(t)
      } finally {
        try src.close() catch {
          case _: Throwable =>
        }
      }
    )

  }

  /** Collects a child process's stdout and stderr, and echoes them to the console as the Proc asks.
    *
    * Every byte read from the child is kept in the result: a line action (Os.Proc.outLineAction and
    * errLineAction) only decides whether a line is echoed to the console. A line is offered to its
    * line action once, whole, after its newline has arrived (or at the end, if the last line has
    * none), however the reads split it.
    *
    * Stderr redirected into stdout (Os.Proc.redirectErr) is treated as stdout: it uses stdout's line
    * action and is echoed to the console's stdout, whether or not stderr is buffered.
    *
    * f is called by the threads reading the child's output; result (a run that completed) or
    * cancelled (a run ended by a timeout or an interruption) by the thread that ran it. A completed
    * run's output has been read to the end, so it is complete, and its unterminated last line is
    * offered to the line action. A cancelled run returns what had been read, without calling a line
    * action or waiting for one: the output read so far is kept under a lock that is never held while
    * a line action or the console runs. Anything read after the end is dropped.
    *
    * A failure while reading or handling the output (for example, a line action that throws) stops
    * the line handling and echo, on both streams, but not the collection; result reports it, and is
    * then not ok.
    */
  final class ProcOutput(p: Os.Proc) {
    private val out = new java.io.ByteArrayOutputStream()
    private val err = new java.io.ByteArrayOutputStream()
    // Pending (unterminated) line bytes, per stream. Each is used only by its stream's reader thread,
    // under that stream's handling lock, which fEnd takes only if it is free.
    private val outLine = new java.io.ByteArrayOutputStream()
    private val errLine = new java.io.ByteArrayOutputStream()
    private val outHandling = new java.util.concurrent.locks.ReentrantLock()
    private val errHandling = new java.util.concurrent.locks.ReentrantLock()
    private val newLine: Byte = '\n'.toByte
    @volatile private var ended: Boolean = false
    @volatile private var failure: Throwable = null

    def fOut(bytes: Array[Byte], n: Int): Unit = f(F, bytes, n)

    def fErr(bytes: Array[Byte], n: Int): Unit = f(T, bytes, n)

    def f(isErr: B, bytes: Array[Byte], n: Int): Unit = {
      val shouldHandle: Boolean = this.synchronized {
        if (ended || n <= 0) false
        else {
          (if (isErr) err else out).write(bytes, 0, n)
          failure == null
        }
      }
      if (shouldHandle) {
        val handling = if (isErr) errHandling else outHandling
        handling.lock()
        try {
          if (shouldContinue) handle(isErr, bytes, n)
        } catch {
          case t: Throwable => fail(t)
        } finally {
          handling.unlock()
        }
      }
    }

    def fail(t: Throwable): Unit = this.synchronized {
      if (failure == null) failure = t
    }

    private def shouldContinue: Boolean = !ended && failure == null

    /** Ends the collection of a completed run and returns the (out, err) strings; with redirectErr,
      * err is in out. */
    def fEnd(): (String, String) = end(T)

    private def end(isComplete: Boolean): (String, String) = {
      val first: Boolean = this.synchronized {
        val r = !ended
        ended = true
        r
      }
      if (first && isComplete) {
        lineEnd(F)
        lineEnd(T)
      }
      this.synchronized {
        if (p.isErrAsOut && err.size != 0) {
          val o = new java.io.ByteArrayOutputStream(out.size + err.size)
          out.writeTo(o)
          err.writeTo(o)
          (String(o.toString(SC.UTF_8.name)), String(""))
        } else if (p.isErrAsOut) (String(out.toString(SC.UTF_8.name)), String(""))
        else (String(out.toString(SC.UTF_8.name)), String(err.toString(SC.UTF_8.name)))
      }
    }

    /** Ends the collection of a completed run and returns Ext.proc's result. A failure while reading
      * or handling the output turns it into an Exception result, keeping the output collected and the
      * child's exit code if that was not 0. */
    def result(status: Z, exitCode: Z): (Z, Z, String, String) = {
      val (o, e) = end(T)
      failureMessage match {
        case scala.Some(msg) =>
          (Os.Proc.Result.Exception, if (exitCode == 0) -101 else exitCode, o, String(if (e.size == 0) msg else s"$e\n$msg"))
        case _ => (status, exitCode, o, e)
      }
    }

    /** Ends the collection of a run ended by a timeout or an interruption, without calling a line
      * action, and returns Ext.proc's Timeout result; a failure while reading or handling the output
      * is added to err. */
    def cancelled(): (Z, Z, String, String) = {
      val (o, e) = end(F)
      failureMessage match {
        case scala.Some(msg) => (Os.Proc.Result.Timeout, -100, o, String(if (e.size == 0) msg else s"$e\n$msg"))
        case _ => (Os.Proc.Result.Timeout, -100, o, e)
      }
    }

    private def failureMessage: scala.Option[Predef.String] = {
      val t = failure
      if (t == null) return scala.None
      val sw = new java.io.StringWriter
      t.printStackTrace(new PrintWriter(sw))
      scala.Some(s"Failed to handle the output of: ${p.cmds.elements.mkString(" ")}\n$sw")
    }

    private def lineActionOpt(isErr: B): Option[String => B] =
      if (isErr && !p.isErrAsOut) p.errLineActionOpt else p.outLineActionOpt

    private def echo(isErr: B, bytes: Array[Byte], offset: Int, len: Int, addNewLine: B): Unit = {
      if (!p.shouldOutputConsole) return
      if (isErr && !p.isErrAsOut) {
        if (p.isErrBuffered) return
        RuntimeConsole.errWrite(bytes, offset, len)
        if (addNewLine) RuntimeConsole.errPrintln()
        RuntimeConsole.errFlush()
      } else {
        RuntimeConsole.outWrite(bytes, offset, len)
        if (addNewLine) RuntimeConsole.outPrintln()
        RuntimeConsole.outFlush()
      }
    }

    private def handle(isErr: B, bytes: Array[Byte], n: Int): Unit = {
      lineActionOpt(isErr) match {
        case Some(la) =>
          val pending = if (isErr) errLine else outLine
          var start = 0
          var i = 0
          // stop as soon as the other stream fails or the run ends, not just at the next read
          while (i < n && shouldContinue) {
            if (bytes(i) == newLine) {
              pending.write(bytes, start, i - start)
              val lineBytes = pending.toByteArray
              pending.reset()
              if (la(String(new Predef.String(lineBytes, SC.UTF_8))) && shouldContinue) echo(isErr, lineBytes, 0, lineBytes.length, T)
              start = i + 1
            }
            i = i + 1
          }
          if (start < n && shouldContinue) pending.write(bytes, start, n - start)
        case _ => echo(isErr, bytes, 0, n, F)
      }
    }

    // Offers what is left of a completed run's last line to its line action, unless handling has
    // failed. Its reader has finished, so the lock is free; tryLock only guards against a reader
    // that has not.
    private def lineEnd(isErr: B): Unit = {
      val handling = if (isErr) errHandling else outHandling
      if (!handling.tryLock()) return
      try {
        val pending = if (isErr) errLine else outLine
        if (failure == null && pending.size != 0) {
          val lineBytes = pending.toByteArray
          pending.reset()
          lineActionOpt(isErr) match {
            case Some(la) if la(String(new Predef.String(lineBytes, SC.UTF_8))) => echo(isErr, lineBytes, 0, lineBytes.length, F)
            case _ =>
          }
        }
      } catch {
        case t: Throwable => fail(t)
      } finally {
        handling.unlock()
      }
    }
  }

  def proc(cmds: ISZ[String],
           wd: String,
           envMap: ISZ[(String, String)],
           shouldAddEnv: B,
           in: Option[String],
           isErrAsOut: B,
           shouldOutputConsole: B,
           isErrBuffered: B,
           shouldPrintEnv: B,
           shouldPrintCommands: B,
           timeoutInMillis: Z,
           shouldUseStandardLib: B,
           isScript: B,
           hasOutLineAction: B,
           outLineAction: String => B,
           hasErrLineAction: B,
           errLineAction: String => B): (Z, Z, String, String) = {
    val outLineActionOpt: Option[String => B] = if (hasOutLineAction) Some(outLineAction) else None()
    val errLineActionOpt: Option[String => B] = if (hasErrLineAction) Some(errLineAction) else None()
    val pr = Os.Proc(cmds, wd, envMap, shouldAddEnv, in, isErrAsOut, shouldOutputConsole,
      isErrBuffered, shouldPrintEnv, shouldPrintCommands, timeoutInMillis,
      shouldUseStandardLib, isScript, outLineActionOpt, errLineActionOpt)
    def enhanceJavaCommand(cmds: ISZ[String]): ISZ[String] = {
      def isSireumJava(path: String): B = {
        val f = Os.path(path)
        Os.sireumHomeOpt match {
          case Some(sireumHome) =>
            return (f.name.value == "java" || f.name.value == "java.exe") &&
              ops.StringOps(f.canon.string).startsWith(sireumHome.canon.string)
          case _ => return F
        }
      }
      cmds match {
        case ISZ(first, _*) if isSireumJava(first) =>
          return ISZ[String](first, "--enable-native-access=ALL-UNNAMED") ++ ops.ISZOps(cmds).slice(1, cmds.size)
        case _ => return cmds
      }
    }
    val p: Os.Proc =
      if (pr.isScript)
        if (_osKind == Os.Kind.Win) pr(cmds = ISZ[String]("cmd", "/c") ++ enhanceJavaCommand(pr.cmds))
        else pr(cmds = "sh" +: enhanceJavaCommand(pr.cmds))
      else pr(cmds = enhanceJavaCommand(pr.cmds))
    // Ends a child and its descendants: they are listed first (once a process exits, its children are
    // re-parented and can no longer be found from it, which is why os-lib's destroy misses them), sent
    // SIGTERM, and those still alive after graceMillis are killed. Only ProcessHandle is used, so the
    // child's streams, whose closing can block, are not touched. This is best effort: descendants are
    // listed only while the child is alive (once it is gone, its pid may name another process), so
    // those it left behind earlier, or that start after the listing, are missed; if they cannot be
    // listed (e.g., in a sandbox), the child is ended alone. An interrupt cuts the grace period short.
    def terminateTree(root: ProcessHandle, graceMillis: Long): Unit = {
      val hs = new java.util.ArrayList[ProcessHandle]
      hs.add(root)
      if (root.isAlive) try {
        val ds = new java.util.ArrayList[ProcessHandle]
        root.descendants().forEach(h => {
          ds.add(h)
          ()
        })
        if (root.isAlive) hs.addAll(ds)
      } catch {
        case _: Throwable =>
      }
      def each(f: ProcessHandle => Unit): Unit = hs.forEach(h => try f(h) catch {
        case _: Throwable =>
      })
      each(h => {
        h.destroy()
        ()
      })
      val deadline = System.currentTimeMillis + graceMillis
      try {
        while (hs.stream.anyMatch(h => h.isAlive) && System.currentTimeMillis < deadline) Thread.sleep(10)
      } catch {
        case _: InterruptedException =>
      }
      each(h => if (h.isAlive) {
        h.destroyForcibly()
        ()
      })
    }
    def standardLib(): (Z, Z, String, String) = {
      val m = scala.collection.mutable.Map[Predef.String, Predef.String]()
      if (p.shouldAddEnv) {
        for ((key, value) <- RuntimeEnv.envMap()) {
          m(key) = value
        }
      }
      for ((k, v) <- p.envMap) {
        m(k.value) = v.value
      }
      if (p.shouldPrintEnv) {
        for ((k, v) <- m) {
          println(s"$k = $v")
        }
      }
      if (p.shouldPrintCommands) {
        println(p.cmds.elements.mkString(" "))
      }
      val po = new ProcOutput(p)
      val pOut = new ProcessOutput(po, F)
      def pErr = if (p.isErrAsOut) pOut else new ProcessOutput(po, T)
      val stdin: _root_.os.ProcessInput = p.in match {
        case Some(s) => new os.ProcessInput {
          val r: os.Source = s.value
          def redirectFrom: ProcessBuilder.Redirect = ProcessBuilder.Redirect.PIPE
          def processInput(stdin: => SubProcess.InputStream): scala.Option[Runnable] = scala.Some(() => {
            try {
              r.writeBytesTo(stdin)
            } catch {
              case _: Throwable =>
            } finally {
              try stdin.close() catch {
                case _: Throwable =>
              }
            }
          })
        }
        case _ => _root_.os.Inherit
      }
      // os-lib's own JVM-exit hook (destroyOnExit) is registered before the launch and, when the launch
      // fails, stays registered and tries the launch again at JVM exit; so the child is instead ended
      // at JVM exit by a hook registered once it runs, and removed when Os.proc returns.
      val sp = _root_.os.proc(p.cmds.elements.map(_.value: _root_.os.Shellable)).
        spawn(cwd = _root_.os.Path(toIO(p.wd.value).getCanonicalPath),
          env = m.toMap, stdin = stdin, stdout = pOut, stderr = pErr,
          mergeErrIntoOut = p.isErrAsOut, propagateEnv = false, destroyOnExit = false)
      val root = sp.wrapped.toHandle
      val exitHook = new Thread(new Runnable {
        def run(): Unit = terminateTree(root, 100)
      }, "Os.proc exit")
      try Runtime.getRuntime.addShutdownHook(exitHook) catch {
        case _: IllegalStateException =>
          // The JVM began exiting during the launch (no hook can be added once it has), so nothing
          // would end the child at exit: it is ended now
          terminateTree(root, 100)
          val (_, _, o, e) = po.cancelled()
          val msg = "Not run: the JVM is exiting"
          return (Os.Proc.Result.Exception, -101, o, String(if (e.size == 0) msg else s"$e\n$msg"))
      }
      try {
        // Waits for the child and for all of its output. With a timeout, the wait runs on a helper
        // thread that is given up on (and interrupted) when the timeout passes: after a timeout,
        // os-lib's join(timeout) still waits without a bound for its output readers, so a blocked line
        // action, or a descendant holding a pipe open, would keep Os.proc waiting past its timeout.
        var joiner: Thread = null
        val done: Boolean = try {
          if (p.timeoutInMillis > 0) {
            joiner = new Thread(new Runnable {
              def run(): Unit = try sp.join(-1) catch {
                case _: Throwable =>
              }
            }, "Os.proc join")
            joiner.setDaemon(true)
            joiner.start()
            joiner.join(p.timeoutInMillis.toLong)
            !joiner.isAlive
          } else {
            sp.join(-1)
            true
          }
        } catch {
          case _: InterruptedException => false
        }
        if (done && !sp.isAlive()) {
          return po.result(Os.Proc.Result.Normal, sp.exitCode())
        }
        // Timed out or interrupted
        terminateTree(root, 500)
        if (joiner != null) joiner.interrupt()
        po.cancelled()
      } finally {
        try Runtime.getRuntime.removeShutdownHook(exitHook) catch {
          case _: Throwable =>
        }
      }
    }
    def nuProcess(): (Z, Z, String, String) = {
      val commands = new java.util.ArrayList(p.cmds.elements.map(_.value).asJavaCollection)
      val m = scala.collection.mutable.Map[Predef.String, Predef.String]()
      if (p.shouldAddEnv) {
        for ((key, value) <- RuntimeEnv.envMap()) {
          m(key) = value
        }
      }
      for ((k, v) <- p.envMap) {
        val key = k.toString
        val value = v.toString
        m(key) = value
      }
      if (p.shouldPrintEnv) {
        for ((k, v) <- m) {
          println(s"$k = $v")
        }
      }
      if (p.shouldPrintCommands) {
        println(p.cmds.elements.mkString(" "))
      }
      val npb = new NuProcessBuilder(commands, m.asJava)
      npb.setCwd(toNIO(p.wd.value))
      val po = new ProcOutput(p)
      // Whether the child was launched is decided from NuProcess's own lifecycle callbacks, not from
      // isRunning after start: NuProcess 3.0.0's process factories return the process object even
      // when the launch failed, and a fast child can exit (clearing isRunning on the event thread)
      // before start's caller looks, which used to report a completed run as "Could not execute".
      // onStart runs only once the child is spawned; onExit gets Int.MinValue when the launch failed.
      // On Linux and macOS, NuProcess also reports a child's exit code 127 as Int.MinValue (it cannot
      // tell it from a failed exec), so such a run is reported as not executed, with the output it
      // wrote; on Windows, 127 is reported as is.
      @volatile var started: Boolean = false
      @volatile var launchFailed: Boolean = false
      def couldNotExecute(): (Z, Z, String, String) = {
        val (status, code, out, err) = po.result(Os.Proc.Result.Exception, -101)
        val msg = s"Could not execute command: ${p.cmds.elements.mkString(" ")}"
        (status, code, out, String(if (err.size == 0) msg else s"$err\n$msg"))
      }
      npb.setProcessListener(new NuAbstractProcessHandler {
        override def onStart(nuProcess: NuProcess): Unit = {
          started = true
        }

        override def onExit(statusCode: scala.Int): Unit = {
          launchFailed = statusCode == scala.Int.MinValue
        }

        // Must not throw: NuProcess 3.0.0 then skips compacting the buffer, throws from its event
        // loop, and stops serving its processes, leaving waitFor waiting for good.
        def append(isOut: B, buffer: BB): Unit = try {
          val size = buffer.remaining
          val bytes = new Array[Byte](size)
          for (i <- 0 until size) bytes(i) = (buffer.get)
          if (isOut) po.f(F, bytes, bytes.length) else po.f(T, bytes, bytes.length)
        } catch {
          case t: Throwable => po.fail(t)
        }

        // A closed callback can still carry the stream's last bytes, so it is collected too.
        override def onStderr(buffer: BB, closed: Boolean): Unit = {
          append(F, buffer)
        }

        override def onStdout(buffer: BB, closed: Boolean): Unit = {
          append(T, buffer)
        }
      })
      val np = npb.start()
      if (np != null && started && !launchFailed) {
        p.in match {
          case Some(in) if np.isRunning =>
            try {
              np.writeStdin(BB.wrap(in.value.getBytes(SC.UTF_8)))
              np.closeStdin(false)
            } catch {
              case _: IllegalStateException => // stdin was closed by the child exiting; collect its result
            }
          case _ =>
        }
        try {
          val exitCode = np.waitFor(if (p.timeoutInMillis > 0) p.timeoutInMillis.toLong else 0, TU.MILLISECONDS)
          if (exitCode != scala.Int.MinValue) {
            return po.result(Os.Proc.Result.Normal, exitCode)
          }
          if (launchFailed) {
            return couldNotExecute()
          }
        } catch {
          case _: InterruptedException =>
        }
        if (np.isRunning) try {
          np.destroy(false)
          np.waitFor(500, TU.MICROSECONDS)
        } catch {
          case _: Throwable =>
        }
        if (np.isRunning)
          try np.destroy(true)
          catch {
            case _: Throwable =>
          }
        po.cancelled()
      } else couldNotExecute()
    }
    try {
      val useStandardLib = isNative || p.shouldUseStandardLib || (_osKind match {
        // NuProcess 3.0.0 on macOS closes the child's pipes when it sees the child exit, without
        // reading what is still in them, so a child's last output could be lost
        case Os.Kind.Mac => T
        case Os.Kind.LinuxArm => T
        case Os.Kind.Unsupported => T
        case _ => F
      })
      if (useStandardLib) {
        standardLib()
      } else {
        try {
          nuProcess()
        } catch {
          case _: UnsatisfiedLinkError | _: NumberFormatException | _: ExceptionInInitializerError | _: NoSuchMethodError | _: java.lang.NoClassDefFoundError =>
            isNative = T
            standardLib()
        }
      }
    } catch {
      case t: Throwable =>
        val sw = new java.io.StringWriter
        t.printStackTrace(new PrintWriter(sw))
        (Os.Proc.Result.Exception, -101, "", sw.toString)
    }
  }

  def pathString(o: Any): Predef.String = {
    val r = o match {
      case o: OsProto.Path => o.string.value.replace(' ', '␣')
      case (o: OsProto.Path, sep) => st"${(o.string.value.replace(' ', '␣'), sep.toString)}".render.value
      case _ => o.toString
    }
    r
  }

  def size(path: String): Z = toIO(path).length

  private def digest(path: String, name: String, numOfBytes: Z): String = {
    var md = java.security.MessageDigest.getInstance(name.value)
    val is = new java.io.FileInputStream(toIO(path))
    val dis = new java.security.DigestInputStream(new BIS(is), md)
    while (dis.read() != -1) {}
    dis.close()
    md = dis.getMessageDigest
    val digest = md.digest()
    val s = ISZ((for (d <- digest) yield U8(d)).toSeq: _*)
    st"${(if (numOfBytes > 0) Jen.IS(s).take(numOfBytes).toISZ else s, "")}".render.value.toLowerCase
  }

  private def toIO(path: String): JFile = new JFile(path.value)

  private def toNIO(path: String): JPath = JPaths.get(path.value)

  class CodepointStream(reader: java.io.Reader) extends java.io.Closeable {
    def read(): Int = {
      val unit0 = reader.read
      if (unit0 < 0) return unit0 // EOF
      if (!Character.isHighSurrogate(unit0.toChar)) return unit0
      val unit1 = reader.read
      if (unit1 < 0) return unit1
      if (!Character.isLowSurrogate(unit1.toChar)) halt("Invalid surrogate pair")
      return Character.toCodePoint(unit0.toChar, unit1.toChar)
    }

    override def close(): Unit = {
      reader.close()
    }
  }
}
