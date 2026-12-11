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

import org.sireum.test._

import scala.util.{Failure, Success, Try}

class RangeTest extends TestSuite {

  val numOfRandomTests = 64

  val tests = Tests {

    "N64 is bounded by 2^64 - 1" - {

      * - {
        // N64's declared maximum used to be 2^64 + 1, so 2^64 and 2^64 + 1 were valid N64 values
        val max = scala.BigInt(1) << 64
        def fails(p: => Any): scala.Boolean = Try(p).isFailure
        assert(N64.Max.toMP == Z(max - 1))
        assert(N64(Z(max - 1)).toMP == Z(max - 1))
        assert(conversions.Z.toN64(Z(max - 1)).toMP == Z(max - 1))
        assert(fails(N64(Z(max))), "N64(2^64)")
        assert(fails(N64(Z(max + 1))), "N64(2^64 + 1)")
        assert(fails(conversions.Z.toN64(Z(max))), "Z.toN64(2^64)")
        assert(fails(N64.Max + N64(Z(1))), "N64.Max + 1")
      }

    }

    "Z64 multiplication checks the mathematical product" - {

      * - {
        // the product used to wrap to 0 through Z's multiplication and so passed the range check
        val min = Z64(Z(scala.Long.MinValue))
        def outOfRange(p: => Z64): scala.Boolean = Try(p) match {
          case Failure(_: java.lang.AssertionError) => true
          case _ => false
        }
        for (k <- scala.List(Z64(Z(2)), Z64(Z(64)), min, Z64(Z(-2)), Z64(Z(4294967296L)))) {
          assert(outOfRange(min * k), s"Z64.Min * $k should fail the range check")
          assert(outOfRange(k * min), s"$k * Z64.Min should fail the range check")
        }
        val p32 = Z64(Z(4294967296L))
        assert(outOfRange(p32 * p32), "2^32 * 2^32 should fail the range check")
        assert(min * Z64(Z(1)) == min)
        assert(Z64(Z(-(1L << 62))) * Z64(Z(2)) == min)
        assert(Z64(Z(scala.Long.MaxValue)) * Z64(Z(-1)) == Z64(Z(-scala.Long.MaxValue)))
      }

    }

    "N" - {

      * - assert(N.hasMin)

      * - assert(!N.hasMax)

      * - {
        for (_ <- 0 until numOfRandomTests) {
          assert(N.random >= N(0))
        }
      }

    }

    "One10i" - {

      import One10i._

      * - assert(!One10i.isSigned)

      * - assert(!One10i.isBitVector)

      * - assert(One10i.hasMin)

      * - assert(One10i.hasMax)

      * - assert(One10i.Index =~ one10i"1")

      * - assert(One10i.Min =~ one10i"1")

      * - assert(One10i.Max =~ one10i"10")

      * - assert(One10i.Name =~ "One10i")

      * - {
        val s = IS[One10i, Z](1, 2)
        assert(s.firstIndex == one10i"1" & s.lastIndex == one10i"2")
      }

      * - {
        val s = MS[One10i, Z](1, 2)
        assert(s.firstIndex == one10i"1" & s.lastIndex == one10i"2")
      }

      val x = one10i"10"

      * - assert(x.toIndex =~ z"9")

      * - assert(!x.isSigned)

      * - assert(!x.isBitVector)

      * - assert(x.hasMin)

      * - assert(x.hasMax)

      * - assert(x.Index =~ one10i"1")

      * - assert(x.Min =~ one10i"1")

      * - assert(x.Max =~ one10i"10")

      * - assert(x.Name =~ "One10i")

      * - assert(x.value =~ z"10")

      * - assert(x - one10i"9" =~ One10i.Min)

      * - assert(x.decrease.increase =~ x)

      * - {
        for (_ <- 0 until numOfRandomTests) {
          val v = One10i.random
          assert(One10i.Min <= v)
          assert(v <= One10i.Max)
        }
      }

      val random = new _root_.java.util.Random

      def rand(): Int = random.nextInt(10) + 1

      * - {
        for ((op, op1, op2) <- scala.List[(Predef.String,
                                     One10i => One10i => One10i,
                                     Int => Int => Int)](("+", _.+, _.+),
                                                         ("-", _.-, _.-),
                                                         ("*", _.*, _.*),
                                                         ("/", _./, _./),
                                                         ("%", _.%, _.%))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            var m = rand()
            while (m == 0 && (op == "/" || op == "%")) m = rand()
            Try(op1(One10i(n))(One10i(m)).toBigInt.toInt) match {
              case Success(r) => assert(r =~ op2(n)(m))
              case Failure(_) =>
                val ir = op2(n)(m)
                assert(
                  !(One10i.Min.toBigInt <= ir && ir <= One10i.Max.toBigInt))
            }
          }
        }
      }

      * - {
        for ((_, op1, op2) <- scala.List[(Predef.String,
                                    One10i => One10i => B,
                                    Int => Int => scala.Boolean)](
               (">", _.>, _.>),
               (">=", _.>=, _.>=),
               ("<", _.<, _.<),
               ("<=", _.<=, _.<=),
               ("==", _.==, _.==),
               ("!=", _.!=, _.!=))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            val m = rand()
            assert(op1(One10i(n))(One10i(m)).value =~ op2(n)(m))
          }
        }
      }
    }

    "M1_16" - {

      import M1_16._

      * - assert(M1_16.isSigned)

      * - assert(!M1_16.isBitVector)

      * - assert(M1_16.hasMin)

      * - assert(M1_16.hasMax)

      * - assert(M1_16.Index =~ m1_16"0")

      * - assert(M1_16.Min =~ m1_16"-1")

      * - assert(M1_16.Max =~ m1_16"16")

      * - assert(M1_16.Name =~ "M1_16")

      * - {
        val s = IS[M1_16, Z](1)
        assert(s.firstIndex == m1_16"0" & s.lastIndex == m1_16"0")
      }

      * - {
        val s = MS[M1_16, Z](1)
        assert(s.firstIndex == m1_16"0" & s.lastIndex == m1_16"0")
      }

      val x = m1_16"10"

      * - assert(x.toIndex =~ z"10")

      * - assert(x.isSigned)

      * - assert(x.Index =~ m1_16"0")

      * - assert(x.Min =~ m1_16"-1")

      * - assert(x.Max =~ m1_16"16")

      * - assert(x.Name =~ "M1_16")

      * - assert(x.value =~ z"10")

      * - assert(x - m1_16"11" =~ M1_16.Min)

      * - assert(x.decrease.increase =~ x)

      * - {
        for (_ <- 0 until numOfRandomTests) {
          val v = M1_16.random
          assert(M1_16.Min <= v)
          assert(v <= M1_16.Max)
        }
      }

      val random = new _root_.java.util.Random

      def rand(): Int = random.nextInt(18) - 1

      * - {
        for ((op, op1, op2) <- scala.List[(Predef.String,
                                     M1_16 => M1_16 => M1_16,
                                     Int => Int => Int)](("+", _.+, _.+),
                                                         ("-", _.-, _.-),
                                                         ("*", _.*, _.*),
                                                         ("/", _./, _./),
                                                         ("%", _.%, _.%))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            var m = rand()
            while (m == 0 && (op == "/" || op == "%")) m = rand()
            Try(op1(M1_16(n))(M1_16(m)).toBigInt.toInt) match {
              case Success(r) => assert(r =~ op2(n)(m))
              case Failure(_) =>
                val ir = op2(n)(m)
                assert(!(M1_16.Min.toBigInt <= ir && ir <= M1_16.Max.toBigInt))
            }
          }
        }
      }

      * - {
        for ((_, op1, op2) <- scala.List[(Predef.String,
                                    M1_16 => M1_16 => B,
                                    Int => Int => scala.Boolean)](
               (">", _.>, _.>),
               (">=", _.>=, _.>=),
               ("<", _.<, _.<),
               ("<=", _.<=, _.<=),
               ("==", _.==, _.==),
               ("!=", _.!=, _.!=))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            val m = rand()
            assert(op1(M1_16(n))(M1_16(m)).value =~ op2(n)(m))
          }
        }
      }
    }
  }
}
