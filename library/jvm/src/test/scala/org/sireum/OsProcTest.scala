/*
 * Copyright (c) 2017-2026,Robby, Kansas State University
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */

package org.sireum

import org.sireum.$internal.RuntimeConsole
import org.sireum.test._

import java.nio.charset.StandardCharsets
import java.util.concurrent.{CountDownLatch, TimeUnit}

// How Os.proc collects a child's output and echoes it (Os_Ext.ProcOutput). Most cases feed chosen
// chunks to ProcOutput directly, because a real child cannot pin down where the reads split.
class OsProcTest extends TestSuite {

  val nl: Predef.String = System.lineSeparator()

  def isJson(s: String): B = ops.StringOps(s).startsWith("{")

  def proc(la: Option[String => B]): Os.Proc = {
    val p = Os.proc(ISZ[String]("unused")).console
    la match {
      case Some(f) => p.outLineAction(f)
      case _ => p
    }
  }

  def bytes(s: Predef.String): Array[Byte] = s.getBytes(StandardCharsets.UTF_8)

  def feed(po: Os_Ext.ProcOutput, isErr: B, s: Predef.String): Unit = {
    val b = bytes(s)
    po.f(isErr, b, b.length)
  }

  // runs body with RuntimeConsole captured; returns its value and the console's (out, err)
  def captured[T](body: => T): (T, Predef.String, Predef.String) = {
    RuntimeConsole.beginCapture()
    var c: Array[Predef.String] = null
    val r = try body finally c = RuntimeConsole.endCapture()
    (r, c(0), c(1))
  }

  // feeds stdout chunks to a fresh ProcOutput; returns the result and the console's (out, err)
  def run(p: Os.Proc, chunks: Array[Byte]*): ((Z, Z, String, String), Predef.String, Predef.String) =
    runWith(p, chunks.map(c => (F: B, c)): _*)

  def runWith(p: Os.Proc, chunks: (B, Array[Byte])*): ((Z, Z, String, String), Predef.String, Predef.String) =
    captured {
      val po = new Os_Ext.ProcOutput(p)
      for ((isErr, c) <- chunks) po.f(isErr, c, c.length)
      po.result(Os.Proc.Result.Normal, 0)
    }

  // runs body on another thread and fails if it has not finished within millis, interrupting it
  def within[T](millis: Long)(body: => T): T = {
    var r: Option[T] = None()
    var e: Throwable = null
    val t = new Thread(() => try r = Some(body) catch {
      case x: Throwable => e = x
    })
    t.setDaemon(true)
    t.start()
    t.join(millis)
    if (t.isAlive) {
      t.interrupt()
      t.join(1000)
      assert(F, s"did not finish within $millis ms")
    }
    if (e != null) throw e
    r.get
  }

  def isOk(r: (Z, Z, String, String)): B = Os.Proc.Result(r._1, r._2, r._3, r._4).ok

  "a newline-only read after a read ending mid-line" in {
    // the shape of the arm64 "Failed to load project" runs: used to throw and stop collecting
    val (r, out, _) = run(proc(Some(_ => T)), bytes("first\nabc"), bytes("\n"), bytes("{}\n"))
    assert(r._1 == Os.Proc.Result.Normal && r._2 == Z(0))
    assert(r._3 == String("first\nabc\n{}\n"))
    assert(out == s"first${nl}abc$nl{}$nl")
  }

  "newline-only reads" in {
    val (r, out, _) = run(proc(Some(_ => T)), bytes("\n"), bytes("\n\n"), bytes("x\n"))
    assert(r._3 == String("\n\n\nx\n"))
    assert(out == s"$nl$nl${nl}x$nl")
  }

  "a filtered line in the middle of a read is kept" in {
    val (r, out, _) = run(proc(Some(s => !isJson(s))), bytes("progress\n{  \"type\" : \"Project\"}\nafter\n"))
    assert(r._3 == String("progress\n{  \"type\" : \"Project\"}\nafter\n"))
    assert(out == s"progress${nl}after$nl")
  }

  "a filtered line split across reads is offered whole" in {
    var seen = ISZ[String]()
    val (r, out, _) = run(proc(Some(s => { seen = seen :+ s; !isJson(s) })),
      bytes("a\n{js"), bytes("on-part"), bytes("}\nb\n"))
    assert(seen == ISZ[String]("a", "{json-part}", "b"))
    assert(r._3 == String("a\n{json-part}\nb\n"))
    assert(out == s"a${nl}b$nl")
  }

  "a UTF-8 character split across reads" in {
    var seen = ISZ[String]()
    val e = bytes("é")
    val (r, _, _) = run(proc(Some(s => { seen = seen :+ s; T })),
      bytes("x\na") :+ e(0), Array(e(1)) ++ bytes("\n"))
    assert(seen == ISZ[String]("x", "aé"))
    assert(r._3 == String("x\naé\n"))
  }

  "a UTF-8 character split right after a newline" in {
    var seen = ISZ[String]()
    val e = bytes("é")
    val (r, _, _) = run(proc(Some(s => { seen = seen :+ s; T })), bytes("x\n") :+ e(0), Array(e(1)) ++ bytes("y\n"))
    assert(seen == ISZ[String]("x", "éy"))
    assert(r._3 == String("x\néy\n"))
  }

  "an unterminated last line is offered once at the end" in {
    var seen = ISZ[String]()
    val (r, out, _) = run(proc(Some(s => { seen = seen :+ s; T })), bytes("x\ny"), bytes("z"))
    assert(seen == ISZ[String]("x", "yz"))
    assert(r._3 == String("x\nyz"))
    assert(out == s"x${nl}yz")
    val (r2, out2, _) = run(proc(Some(s => !isJson(s))), bytes("x\n{y"))
    assert(r2._3 == String("x\n{y"))
    assert(out2 == s"x$nl")
  }

  "empty reads are ignored" in {
    val (r, out, _) = run(proc(Some(_ => T)), Array[Byte](), bytes("x\n"), Array[Byte]())
    assert(r._3 == String("x\n") && out == s"x$nl")
  }

  "only the first n bytes of a reused buffer are read" in {
    val (r, out, _) = captured {
      val po = new Os_Ext.ProcOutput(proc(Some(_ => T)))
      val buffer = bytes("a\nSTALE\n")
      po.f(F, buffer, 2)
      val buffer2 = bytes("bc\nSTALE\n")
      po.f(F, buffer2, 1)
      po.result(Os.Proc.Result.Normal, 0)
    }
    assert(r._3 == String("a\nb") && out == s"a${nl}b")
  }

  "no line action echoes raw bytes" in {
    val (r, out, _) = run(proc(None()), bytes("a\nb"), bytes("c"))
    assert(r._3 == String("a\nbc") && out == "a\nbc")
  }

  "stdout and stderr use their own line actions" in {
    val p = proc(Some(s => s != String("o-hidden"))).errLineAction(s => s != String("e-hidden"))
    val (r, out, err) = runWith(p, (F, bytes("o\no-hidden\ne-hidden\n")), (T, bytes("e\ne-hidden\no-hidden\n")))
    assert(r._3 == String("o\no-hidden\ne-hidden\n") && r._4 == String("e\ne-hidden\no-hidden\n"))
    assert(out == s"o${nl}e-hidden$nl" && err == s"e${nl}o-hidden$nl")
  }

  "a throwing line action keeps collecting and makes the result not ok" in {
    val (r, out, _) = run(proc(Some(s => if (s == String("boom")) halt("boom") else T)),
      bytes("a\nboom\nb\n"), bytes("c\n"))
    assert(r._1 == Os.Proc.Result.Exception && r._2 == Z(-101) && !isOk(r))
    assert(r._3 == String("a\nboom\nb\nc\n"))
    assert(ops.StringOps(r._4).contains("Failed to handle the output of"))
    assert(out == s"a$nl")
  }

  "a failure keeps the child's non-zero exit code and its stderr" in {
    val (r, _, _) = captured {
      val po = new Os_Ext.ProcOutput(proc(Some(_ => halt("boom"))))
      feed(po, T, "e\n")
      feed(po, F, "x\n")
      po.result(Os.Proc.Result.Normal, 3)
    }
    assert(r._1 == Os.Proc.Result.Exception && r._2 == Z(3) && r._3 == String("x\n"))
    assert(ops.StringOps(r._4).startsWith("e\n") && ops.StringOps(r._4).contains("Failed to handle the output of"))
  }

  "a failure during a timeout leaves it a timeout, and is reported" in {
    val (r, _, _) = captured {
      val po = new Os_Ext.ProcOutput(proc(Some(_ => halt("boom"))))
      feed(po, F, "x\n")
      po.cancelled()
    }
    assert(r._1 == Os.Proc.Result.Timeout && r._2 == Z(-100) && r._3 == String("x\n"))
    assert(ops.StringOps(r._4).contains("Failed to handle the output of"))
  }

  "a child's own exit code -100 does not hide a failure" in {
    val (r, _, _) = captured {
      val po = new Os_Ext.ProcOutput(proc(Some(_ => halt("boom"))))
      feed(po, F, "x\n")
      po.result(Os.Proc.Result.Normal, -100)
    }
    assert(r._1 == Os.Proc.Result.Exception && r._2 == Z(-100) && !isOk(r))
    assert(ops.StringOps(r._4).contains("Failed to handle the output of"))
  }

  "a failure at the end keeps the output and makes the result not ok" in {
    val (r, _, _) = run(proc(Some(s => if (s == String("tail")) halt("tail") else T)), bytes("a\ntail"))
    assert(r._1 == Os.Proc.Result.Exception && r._3 == String("a\ntail"))
  }

  "the reader keeps draining after a failure, and reports a failed read" in {
    def pump(po: Os_Ext.ProcOutput, in: java.io.InputStream): Unit =
      new Os_Ext.ProcessOutput(po, F).processOutput(new os.SubProcess.OutputStream(in)).get.run()
    // a failing handler: everything is still read and kept
    val (r, _, _) = captured {
      val po = new Os_Ext.ProcOutput(proc(Some(_ => halt("boom"))))
      val in = new java.io.ByteArrayInputStream(bytes("a\n" * 5000))
      pump(po, in)
      assert(in.available == 0)
      po.result(Os.Proc.Result.Normal, 0)
    }
    assert(r._1 == Os.Proc.Result.Exception && r._3.size == Z(10000))
    // a failing read: what was read is kept, and the result is not ok
    val (r2, _, _) = captured {
      val po = new Os_Ext.ProcOutput(proc(Some(_ => T)))
      val in = new java.io.SequenceInputStream(new java.io.ByteArrayInputStream(bytes("a\n")), new java.io.InputStream {
        override def read(): Int = throw new java.io.IOException("read")
      })
      pump(po, in)
      po.result(Os.Proc.Result.Normal, 0)
    }
    assert(r2._1 == Os.Proc.Result.Exception && r2._3 == String("a\n"))
  }

  "output after the end is dropped" in {
    val (_, out, _) = captured {
      val po = new Os_Ext.ProcOutput(proc(Some(_ => T)))
      feed(po, F, "a\n")
      assert(po.fEnd()._1 == String("a\n"))
      feed(po, F, "late\n")
      assert(po.fEnd()._1 == String("a\n"))
    }
    assert(out == s"a$nl")
  }

  "the end does not wait for a blocked line action" in {
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val po = new Os_Ext.ProcOutput(proc(Some(s => {
      if (s == String("block")) {
        entered.countDown()
        release.await()
      }
      T
    })))
    val reader = new Thread(() => feed(po, F, "a\nblock\nb\npartial"))
    reader.setDaemon(true)
    try {
      reader.start()
      assert(entered.await(10, TimeUnit.SECONDS))
      val r = within(5000)(po.cancelled())
      assert(r._1 == Os.Proc.Result.Timeout && r._3 == String("a\nblock\nb\npartial"))
    } finally release.countDown()
    reader.join(10000)
    assert(!reader.isAlive)
    assert(po.fEnd()._1 == String("a\nblock\nb\npartial"))
  }

  "a cancelled run does not offer its last line" in {
    var seen = ISZ[String]()
    val release = new CountDownLatch(1)
    val po = new Os_Ext.ProcOutput(proc(Some(s => {
      seen = seen :+ s
      if (s == String("tail")) release.await()
      T
    })))
    try {
      captured(feed(po, F, "ready\ntail"))
      val r = within(5000)(po.cancelled())
      assert(r._1 == Os.Proc.Result.Timeout && r._2 == Z(-100) && r._3 == String("ready\ntail"))
      assert(seen == ISZ[String]("ready"))
    } finally release.countDown()
  }

  "a failure on one stream stops the other stream's current read" in {
    var seen = ISZ[String]()
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val p = proc(Some(s => {
      seen = seen :+ s
      if (s == String("a")) {
        entered.countDown()
        release.await()
      }
      T
    })).errLineAction(_ => halt("stderr"))
    val po = new Os_Ext.ProcOutput(p)
    val reader = new Thread(() => feed(po, F, "a\nb\nc\n"))
    reader.setDaemon(true)
    val (r, _, _) = captured {
      try {
        reader.start()
        assert(entered.await(10, TimeUnit.SECONDS))
        feed(po, T, "e\n")
      } finally release.countDown()
      reader.join(10000)
      assert(!reader.isAlive)
      po.result(Os.Proc.Result.Normal, 0)
    }
    assert(seen == ISZ[String]("a"))
    assert(r._1 == Os.Proc.Result.Exception && r._3 == String("a\nb\nc\n") && ops.StringOps(r._4).startsWith("e\n"))
  }

  "redirected stderr is treated as stdout, buffered or not" in {
    for (p <- Seq(proc(Some(s => !isJson(s))).redirectErr, proc(Some(s => !isJson(s))).redirectErr.bufferErr)) {
      val (r, out, err) = runWith(p, (F, bytes("o\n")), (T, bytes("e\n{j}\ne")), (T, bytes("2")))
      assert(r._3 == String("o\ne\n{j}\ne2") && r._4 == String(""))
      assert(out == s"o${nl}e${nl}e2" && err == "")
    }
  }

  "redirected stderr is appended once, however often the end is asked for" in {
    val po = new Os_Ext.ProcOutput(proc(None()).redirectErr)
    captured {
      feed(po, F, "o\n")
      feed(po, T, "e\n")
    }
    assert(po.fEnd() == ((String("o\ne\n"), String(""))))
    assert(po.fEnd() == ((String("o\ne\n"), String(""))))
  }

  "buffered stderr is kept but not echoed" in {
    val (r, out, err) = runWith(proc(None()).bufferErr, (F, bytes("o\n")), (T, bytes("e\n")))
    assert(r._3 == String("o\n") && r._4 == String("e\n"))
    assert(out == "o\n" && err == "")
  }

  val splitScript: Predef.String =
    "printf 'first\\nabc'; sleep 0.3; printf '\\n'; sleep 0.3; printf '{js'; sleep 0.3; printf 'on}\\nlast\\n'"

  "a child's split writes, through the default and the standard backend" in {
    if (!Os.isWin) {
      for (standard <- Seq(T, F)) {
        val p0 = Os.proc(ISZ[String]("bash", "-c", splitScript)).outLineAction(s => !isJson(s))
        // the old collector failed fast on the standard backend, but hung for good on NuProcess
        val r = within(30000)((if (standard) p0.standard else p0).run())
        assert(r.ok)
        assert(r.out == String("first\nabc\n{json}\nlast\n"))
      }
    }
  }

  // Of the platforms tested here, Os.proc uses NuProcess only on Linux amd64; it always uses the
  // standard backend on macOS and Linux ARM (Windows is not tested)
  val usesNuProcess: B = Os.kind == Os.Kind.Linux

  "a throwing line action on NuProcess returns instead of hanging" in {
    if (usesNuProcess) {
      var threads = ISZ[String]()
      val p = Os.proc(ISZ[String]("bash", "-c", splitScript)).outLineAction(s => {
        threads = threads :+ String(Thread.currentThread.getName)
        halt("boom")
      })
      val r = within(30000)(p.run())
      assert(threads.nonEmpty && ops.StringOps(threads(0)).startsWith("NuProcess"))
      assert(!r.ok && r.exitCode == Z(-101))
      assert(r.out == String("first\nabc\n{json}\nlast\n"))
    }
  }

  // runs n copies of body on k threads at once, so that children exit while the launching threads
  // are busy; returns the results that fail check
  def concurrently[T](k: Int, n: Int)(body: => T)(check: T => B): Seq[T] = {
    val bad = new java.util.concurrent.ConcurrentLinkedQueue[T]
    val pool = java.util.concurrent.Executors.newFixedThreadPool(k)
    try {
      val fs = for (_ <- 0 until n) yield pool.submit(new Runnable {
        def run(): Unit = {
          val r = body
          if (!check(r)) bad.add(r)
        }
      })
      for (f <- fs) f.get(120, TimeUnit.SECONDS)
    } finally pool.shutdownNow()
    import scala.jdk.CollectionConverters._
    bad.asScala.toSeq
  }

  "a child that exits before start's caller looks is not reported as not executed" in {
    // NuProcess clears isRunning on its event thread when the child exits, which can happen before
    // the thread that started it checks; Os.proc used to report such a run as "Could not execute"
    // (-101), with its output dropped. Far more launching threads than cores get some of them
    // descheduled right after start; with the old check, about 4% of these runs failed on a 16-core
    // Mac (before macOS moved to the standard backend)
    if (usesNuProcess) {
      val bad = concurrently(64, 5000)(Os.proc(ISZ[String]("printf", "x")).run())(r => r.ok && r.out == String("x"))
      assert(bad.size == 0, s"${bad.size} of 5000 runs failed, e.g., ${bad.headOption}")
    }
  }

  "a child's output is collected whole when it exits right after writing" in {
    // NuProcess on macOS closes the pipes when the child's exit is reported, dropping whatever the
    // child wrote that had not been read yet (51 of 2000 runs of 200000 lines lost output there), which
    // is why Os.proc uses the standard backend on macOS
    if (!Os.isWin) {
      val n = 50000
      // bash writes the lines itself and exits at once; the line action keeps the reader busy, so
      // that the exit tends to be seen while output is still unread
      val bad = concurrently(64, 1000)(Os.proc(ISZ[String]("bash", "-c", s"printf 'y%.0s\\n' {1..$n}; printf x >&2")).
        outLineAction(_ => T).run())(r => r.ok && r.out.size == 2 * n && r.err == String("x"))
      assert(bad.size == 0, s"${bad.size} of 1000 runs failed, e.g., ${bad.headOption.map(r => (r.exitCode, r.out.size, r.err))}")
    }
  }

  "input to a child that exits without reading it is not reported as not executed" in {
    // writing stdin to a child that already exited threw IllegalStateException out of Os.proc
    if (usesNuProcess) {
      val bad = concurrently(64, 500)(Os.proc(ISZ[String]("true")).input(String("x" * 100000)).run())(r => r.ok)
      assert(bad.size == 0, s"${bad.size} of 500 runs failed, e.g., ${bad.headOption}")
    }
  }

  "a command that cannot be launched is reported as not executed, through the default and the standard backend" in {
    if (!Os.isWin) {
      for (standard <- Seq(T, F)) {
        val p0 = Os.proc(ISZ[String]("/nonexistent/sireum-os-proc-test"))
        val r = within(30000)((if (standard) p0.standard else p0).run())
        assert(!r.ok && r.exitCode == Z(-101), s"standard = $standard: $r")
        if (usesNuProcess && !standard) assert(ops.StringOps(r.err).contains("Could not execute command"), r.err.value)
      }
    }
  }

  // the default backend, and the standard one
  def backends(p: Os.Proc): Seq[(B, Os.Proc)] = Seq((F, p), (T, p.standard))

  "a completed run is reported as Normal, through the default and the standard backend" in {
    if (!Os.isWin) {
      for ((standard, p) <- backends(Os.proc(ISZ[String]("printf", "x")))) {
        val r = within(30000)(p.run())
        assert(r.status == Os.Proc.Result.Normal && r.ok && r.out == String("x"), s"standard = $standard: $r")
      }
    }
  }

  "a child's exit code 127 keeps its output, through the default and the standard backend" in {
    if (!Os.isWin) {
      for ((standard, p) <- backends(Os.proc(ISZ[String]("bash", "-c", "printf o; printf e >&2; exit 127")))) {
        val r = within(30000)(p.run())
        assert(r.out == String("o") && ops.StringOps(r.err).startsWith("e"), s"standard = $standard: $r")
        if (usesNuProcess && !standard) {
          // NuProcess cannot tell an exit code 127 from a failed exec
          assert(r.status == Os.Proc.Result.Exception && r.exitCode == Z(-101) &&
            ops.StringOps(r.err).contains("Could not execute command"), s"standard = $standard: $r")
        } else assert(r.status == Os.Proc.Result.Normal && r.exitCode == Z(127), s"standard = $standard: $r")
      }
    }
  }

  "a timeout is kept while a line action blocks, through the default and the standard backend" in {
    if (!Os.isWin) {
      val release = new CountDownLatch(1)
      try {
        val p0 = Os.proc(ISZ[String]("bash", "-c", "echo a; echo b; exec sleep 30")).timeout(500).outLineAction(_ => {
          release.await()
          T
        })
        for ((standard, p) <- backends(p0)) {
          val start = System.currentTimeMillis
          val r = within(30000)(p.run())
          val elapsed = System.currentTimeMillis - start
          assert(r.status == Os.Proc.Result.Timeout && r.exitCode == Z(-100), s"standard = $standard: $r")
          assert(elapsed < 10000, s"standard = $standard: took $elapsed ms")
        }
        // the helper thread waiting for the standard backend's output readers is not left behind
        assert(eventually(liveThreads("Os.proc join") == 0), s"${liveThreads("Os.proc join")} Os.proc join thread(s) left")
      } finally release.countDown()
    }
  }

  def liveThreads(name: Predef.String): Int = Thread.getAllStackTraces.keySet.toArray(Array[Thread]()).count(t => t.isAlive && t.getName == name)

  // whether cond holds within 5 s
  def eventually(cond: => Boolean): Boolean = {
    val deadline = System.currentTimeMillis + 5000
    while (!cond && System.currentTimeMillis < deadline) Thread.sleep(50)
    cond
  }

  "a command that cannot be launched leaves no JVM-exit hook behind on the standard backend" in {
    // os-lib's own hook was registered before the launch and kept when it failed (its monitor thread
    // then died with the launch's exception, and the hook would try the launch again at JVM exit)
    if (!Os.isWin) {
      val uncaught = new java.util.concurrent.ConcurrentLinkedQueue[Predef.String]
      val old = Thread.getDefaultUncaughtExceptionHandler
      Thread.setDefaultUncaughtExceptionHandler((t: Thread, _: Throwable) => {
        uncaught.add(t.getName)
        ()
      })
      try {
        val r = within(30000)(Os.proc(ISZ[String]("/nonexistent/sireum-os-proc-test")).standard.run())
        assert(!r.ok && r.exitCode == Z(-101), r.toString)
        Thread.sleep(500)
        assert(uncaught.isEmpty && liveThreads("subprocess-shutdown-hook-monitor") == 0, uncaught.toString)
      } finally Thread.setDefaultUncaughtExceptionHandler(old)
    }
  }

  // the pid printed by a child that ignores SIGTERM, which is then still alive
  val termIgnoringChild: ISZ[String] = ISZ[String]("bash", "-c", "trap '' TERM; echo $$; exec sleep 30")

  // whether the process is alive (a Linux zombie, killed but not yet reaped, counts as ended: where
  // the process that adopts orphans does not reap them, as in some containers, it stays a zombie)
  def isAlive(h: ProcessHandle): Boolean = h.isAlive && !(Os.isLinux && (try {
    val stat = new Predef.String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(s"/proc/${h.pid}/stat")))
    stat.substring(stat.lastIndexOf(')') + 2).startsWith("Z")
  } catch {
    case _: Throwable => false
  }))

  // the handle of the process with the given pid, looked up once, so that a later process with the
  // same pid is never taken for it
  def handle(pid: Long): scala.Option[ProcessHandle] = {
    val h = ProcessHandle.of(pid)
    if (h.isPresent) scala.Some(h.get) else scala.None
  }

  // whether the process with the given pid is still alive after up to 5 s (a killed child stays
  // visible until it is reaped)
  def isAlive(pid: Long): Boolean = handle(pid) match {
    case scala.Some(h) =>
      val deadline = System.currentTimeMillis + 5000
      while (isAlive(h) && System.currentTimeMillis < deadline) Thread.sleep(50)
      isAlive(h)
    case _ => false
  }

  "a child that ignores SIGTERM is killed at a timeout, through the default and the standard backend" in {
    if (!Os.isWin) {
      for ((standard, p) <- backends(Os.proc(termIgnoringChild).timeout(1000))) {
        val r = within(30000)(p.run())
        assert(r.status == Os.Proc.Result.Timeout, s"standard = $standard: $r")
        val pid = ops.StringOps(r.out).trim
        assert(pid.value.nonEmpty && !isAlive(java.lang.Long.parseLong(pid.value)), s"standard = $standard: $r")
      }
    }
  }

  "a child that ignores SIGTERM is killed when Os.proc is interrupted, through the default and the standard backend" in {
    if (!Os.isWin) {
      for ((standard, p0) <- backends(Os.proc(termIgnoringChild))) {
        val started = new CountDownLatch(1)
        val p = p0.outLineAction(_ => {
          started.countDown()
          T
        })
        var r: Os.Proc.Result = null
        val t = new Thread(() => r = p.run())
        t.setDaemon(true)
        t.start()
        assert(started.await(30, TimeUnit.SECONDS), s"standard = $standard: the child did not start")
        t.interrupt()
        t.join(10000)
        assert(!t.isAlive && r != null && r.status == Os.Proc.Result.Timeout, s"standard = $standard: $r")
        val pid = ops.StringOps(r.out).trim
        assert(pid.value.nonEmpty && !isAlive(java.lang.Long.parseLong(pid.value)), s"standard = $standard: $r")
      }
    }
  }

  "a descendant that holds the output open and ignores SIGTERM is killed at a timeout on the standard backend" in {
    // the child's own children are listed before it is ended: once it exits (here, at SIGTERM), they
    // are re-parented and can no longer be found from it (NuProcess ends only the child itself).
    // Skipped where processes cannot be listed (e.g., in a macOS sandbox), as the child is then
    // ended alone.
    val canListDescendants: Boolean = try {
      ProcessHandle.current.descendants.count
      true
    } catch {
      case _: Throwable => false
    }
    if (!Os.isWin && canListDescendants) {
      var hs = Seq[ProcessHandle]()
      try {
        val p = Os.proc(ISZ[String]("bash", "-c", "echo $$; (trap '' TERM; exec sleep 30) & echo $!; wait")).timeout(1000).standard
        val r = within(30000)(p.run())
        val pids = ops.StringOps(r.out).trim.value.split('\n').toSeq.filter(_.nonEmpty).map(java.lang.Long.parseLong)
        hs = pids.flatMap(handle)
        assert(r.status == Os.Proc.Result.Timeout && pids.size == 2, r.toString)
        val deadline = System.currentTimeMillis + 5000
        while (hs.exists(h => isAlive(h)) && System.currentTimeMillis < deadline) Thread.sleep(50)
        for (h <- hs) assert(!isAlive(h), s"${h.pid} is alive: $r")
      } finally for (h <- hs) h.destroyForcibly()
    }
  }
}
