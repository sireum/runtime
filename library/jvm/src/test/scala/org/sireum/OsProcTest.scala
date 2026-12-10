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

  "a child's split writes, through both backends" in {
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

  "a throwing line action on NuProcess returns instead of hanging" in {
    // NuProcess is not used on Windows here, nor on Linux ARM, where Os.proc always uses the standard backend
    if (!Os.isWin && Os.kind != Os.Kind.LinuxArm) {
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
}
