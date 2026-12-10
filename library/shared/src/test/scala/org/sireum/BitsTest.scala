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

class BitsTest extends TestSuite {

  val numOfRandomTests = 64

  val tests = Tests {

    "ISB" - {

      import U8._

      * - assert(conversions.ISB.fromISU8(ISZ[U8](u8"4")) == ISZ[B](F, F, T, F, F, F, F, F))

      * - assert(conversions.ISB.toISU8(ISZ[B](T, F, T)) ==  ISZ[U8](u8"5"))

      * - assert(conversions.ISB.toMSU8(ISZ[B](T, T, T, T)) ==  MSZ[U8](u8"0xF"))

      * - {
        val s = ISZ[B](T, T, T, T, F, F, F, F, F, F, F, F, F, F, F, F) :+ F
        val data = s.data.asInstanceOf[Array[Byte]]
        val size = s.size / 8 + (if (s.size % 8 == 0) 0 else 1) // data might have more capacity then the actual size
        assert(data !~= Array[Byte](0xF, 0, 0))
        assert(data.slice(0, size.toInt) =~ Array[Byte](0xF, 0, 0))
        assert(s.firstIndex == 0 & s.lastIndex == s.size - 1)
      }
    }

    "MSB" - {

      import U8._

      * - assert(conversions.MSB.fromMSU8(MSZ[U8](u8"4")) == MSZ[B](F, F, T, F, F, F, F, F))

      * - assert(conversions.MSB.toISU8(MSZ[B](T, F, T)) ==  ISZ[U8](u8"5"))

      * - assert(conversions.MSB.toMSU8(MSZ[B](T, T, T, T)) ==  MSZ[U8](u8"0xF"))

      * - {
        val s = MSZ[B](T, T, T, T, F, F, F, F, F, F, F, F, F, F, F, F) :+ F
        val data = s.data.asInstanceOf[Array[Byte]]
        val size = s.size / 8 + (if (s.size % 8 == 0) 0 else 1) // data might have more capacity then the actual size
        assert(data !~= Array[Byte](0xF, 0, 0))
        assert(data.slice(0, size.toInt) =~ Array[Byte](0xF, 0, 0))
        assert(s.firstIndex == 0 & s.lastIndex == s.size - 1)
      }
    }

    "Checked 64-bit bits multiplication" - {

      * - {
        import org.sireum.test.S64_q
        // range-checked (non-wrapped) 64-bit bits type, bounds +-2^62: the product is checked as a
        // mathematical value (it used to wrap to 0 through Z's multiplication and pass)
        def outOfRange(p: => S64_q): scala.Boolean = Try(p) match {
          case Failure(_: java.lang.AssertionError) => true
          case _ => false
        }
        val p31 = S64_q.fromZ(Z(2147483648L))
        val p32 = S64_q.fromZ(Z(4294967296L))
        assert(outOfRange(p31 * p31), "2^31 * 2^31 = 2^62 exceeds the maximum")
        assert(outOfRange(p32 * p32), "2^32 * 2^32 = 2^64 exceeds the maximum")
        assert((S64_q.fromZ(Z(-2147483648L)) * p31).toMP == Z(-4611686018427387904L), "exact minimum")
        // the wrapped S64 keeps wrapping
        val w32 = S64.fromZ(Z(4294967296L))
        assert((w32 * w32).toMP == Z(0))
        assert((S64.fromZ(Z(scala.Long.MinValue)) * S64.fromZ(Z(2))).toMP == Z(0))
      }

    }

    "S8" - {

      import S8._

      * - assert(S8.isSigned)

      * - assert(S8.isBitVector)

      * - assert(S8.hasMin)

      * - assert(S8.hasMax)

      * - assert(S8.isWrapped)

      * - assert(S8.BitWidth =~ 8)

      * - assert(S8.Index =~ s8"0")

      * - assert(S8.Min =~ s8"-128")

      * - assert(S8.Max =~ s8"127")

      * - assert(S8.Name =~ "S8")

      val x = s8"-114"

      * - assert(x.toIndex =~ z"-114")

      * - assert(x.isSigned)

      * - assert(x.isBitVector)

      * - assert(x.hasMin)

      * - assert(x.hasMax)

      * - assert(x.isWrapped)

      * - assert(x.BitWidth =~ 8)

      * - assert(x.Index =~ s8"0")

      * - assert(x.Min =~ s8"-128")

      * - assert(x.Max =~ s8"127")

      * - assert(x.Name =~ "S8")

      * - assert(x.value =~ -114)

      * - assert(x - s8"15" =~ S8.Max)

      * - assert(x + S8.Min * s8"-2" =~ x)

      * - {
        for (_ <- 0 until numOfRandomTests) {
          val v = S8.random
          assert(S8.Min <= v)
          assert(v <= S8.Max)
        }
      }

      val random = new _root_.java.util.Random

      def rand(): Byte = random.nextInt.toByte

      * - {
        for ((op, op1, op2) <- scala.List[(Predef.String,
                                     S8 => S8 => S8,
                                     Byte => Byte => Int)](("+", _.+, _.+),
                                                           ("-", _.-, _.-),
                                                           ("*", _.*, _.*),
                                                           ("/", _./, _./),
                                                           ("%", _.%, _.%))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            var m = rand()
            while (m == 0 && (op == "/" || op == "%")) m = rand()
            assert(
              op1(S8(n))(S8(m)).toBigInt =~ scala.BigInt(op2(n)(m).toByte))
          }
        }
      }

      * - {
        for ((_, op1, op2) <- scala.List[(Predef.String,
                                    S8 => S8 => S8,
                                    Byte => Int => Int)]((">>", _.>>, _.>>),
                                                         (">>>", _.>>>, _.>>>),
                                                         ("<<", _.<<, _.<<))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            val m = rand()
            assert(
              op1(S8(n))(S8(m)).toBigInt =~ scala.BigInt(
                op2(n)(m.toInt).toByte))
          }
        }
      }

      * - {
        for ((_, op1, op2) <- scala.List[(Predef.String,
                                    S8 => S8 => B,
                                    Byte => Byte => scala.Boolean)](
               (">", _.>, _.>),
               (">=", _.>=, _.>=),
               ("<", _.<, _.<),
               ("<=", _.<=, _.<=),
               ("==", _.==, _.==),
               ("!=", _.!=, _.!=))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            val m = rand()
            assert(op1(S8(n))(S8(m)).value =~ op2(n)(m))
          }
        }
      }

    }

    "U16" - {

      import U16._

      * - assert(!U16.isSigned)

      * - assert(U16.isBitVector)

      * - assert(U16.hasMin)

      * - assert(U16.hasMax)

      * - assert(U16.isWrapped)

      * - assert(U16.BitWidth =~ 16)

      * - assert(U16.Index =~ u16"0")

      * - assert(U16.Min =~ u16"0")

      * - assert(U16.Max =~ u16"65535")

      * - assert(U16.Name =~ "U16")

      val x = u16"14"

      * - assert(x.toIndex =~ z"14")

      * - assert(!x.isSigned)

      * - assert(x.isBitVector)

      * - assert(x.hasMin)

      * - assert(x.hasMax)

      * - assert(x.isWrapped)

      * - assert(x.BitWidth =~ 16)

      * - assert(x.Index =~ u16"0")

      * - assert(x.Min =~ u16"0")

      * - assert(x.Max =~ u16"65535")

      * - assert(x.Name =~ "U16")

      * - assert(x.value =~ 14L)

      * - assert(x - u16"15" =~ U16.Max)

      * - assert(x + U16.Max =~ x.decrease)

      * - {
        for (_ <- 0 until numOfRandomTests) {
          val v = U16.random
          assert(U16.Min <= v)
          assert(v <= U16.Max)
        }
      }

      val random = new _root_.java.util.Random

      def rand(): Short = random.nextInt.toShort

      /*
      * - {
        for ((op, op1, op2) <- scala.List[(Predef.String,
                                     U16 => U16 => U16,
                                     UShort => UShort => UShort)](
               ("+", _.+, _.+),
               ("-", _.-, _.-),
               ("*", _.*, _.*),
               ("/", _./, _./),
               ("%", _.%, _.%))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            var m = rand()
            while (m == 0 && (op == "/" || op == "%")) m = rand()
            val un = UShort(n)
            val um = UShort(m)
            assert(op1(U16(n))(U16(m)).toBigInt =~ op2(un)(um).toBigInt)
          }
        }
      }

      * - {
        for ((_, op1, op2) <- scala.List[(Predef.String,
                                    U16 => U16 => U16,
                                    UShort => Int => UShort)](
               (">>>", _.>>>, _.>>>),
               ("<<", _.<<, _.<<))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            val m = rand()
            val un = UShort(n)
            val um = m.toInt
            assert(op1(U16(n))(U16(m)).toBigInt =~ op2(un)(um).toBigInt)
          }
        }
      }

      * - {
        for ((_, op1, op2) <- scala.List[(Predef.String,
                                    U16 => U16 => B,
                                    UShort => UShort => scala.Boolean)](
               (">", _.>, _.>),
               (">=", _.>=, _.>=),
               ("<", _.<, _.<),
               ("<=", _.<=, _.<=),
               ("==", _.==, _.==),
               ("!=", _.!=, _.!=))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            val m = rand()
            val un = UShort(n)
            val um = UShort(m)
            assert(op1(U16(n))(U16(m)).value =~ op2(un)(um))
          }
        }
      }
      */
    }

    "S16_m2" - {

      import S16_m2._

      * - assert(S16_m2.isSigned)

      * - assert(S16_m2.isBitVector)

      * - assert(S16_m2.hasMin)

      * - assert(S16_m2.hasMax)

      * - assert(!S16_m2.isWrapped)

      * - assert(S16_m2.BitWidth =~ 16)

      * - assert(S16_m2.Index =~ s16_m2"-2")

      * - assert(S16_m2.Min =~ s16_m2"-2")

      * - assert(S16_m2.Max =~ s16_m2"32767")

      * - assert(S16_m2.Name =~ "S16_m2")

      * - {
        val s = IS[S16_m2, Z](1, 2)
        assert(s.firstIndex == s16_m2"-2" & s.lastIndex == s16_m2"-1" & s.size == 2)
      }

      * - {
        val s = MS[S16_m2, Z](1, 2)
        assert(s.firstIndex == s16_m2"-2" & s.lastIndex == s16_m2"-1" & s.size == 2)
      }

      val x = s16_m2"14"

      * - assert(x.toIndex =~ z"16")

      * - assert(x.isSigned)

      * - assert(x.isBitVector)

      * - assert(x.hasMin)

      * - assert(x.hasMax)

      * - assert(!x.isWrapped)

      * - assert(x.BitWidth =~ 16)

      * - assert(x.Index =~ s16_m2"-2")

      * - assert(x.Min =~ s16_m2"-2")

      * - assert(x.Max =~ s16_m2"32767")

      * - assert(x.Name =~ "S16_m2")

      * - assert(x.value =~ 14L)

      * - assert(x - s16_m2"15" =~ s16_m2"-1")

      * - assert(Try(x + S16_m2.Max).isFailure)

      * - {
        for (_ <- 0 until numOfRandomTests) {
          val v = S16_m2.random
          assert(S16_m2.Min <= v)
          assert(v <= S16_m2.Max)
        }
      }

      val random = new _root_.java.util.Random

      def rand(): Short = (random.nextInt(16 + 3) - 2).toShort

      * - {
        for ((op, op1, op2) <- scala.List[(Predef.String,
                                     S16_m2 => S16_m2 => S16_m2,
                                     Short => Short => Int)](("+", _.+, _.+),
                                                             ("-", _.-, _.-),
                                                             ("*", _.*, _.*),
                                                             ("/", _./, _./),
                                                             ("%", _.%, _.%))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            var m = rand()
            while (m == 0 && (op == "/" || op == "%")) m = rand()
            val br = op2(n)(m).toShort.toInt
            Try(op1(S16_m2(n))(S16_m2(m)).toBigInt.toShort) match {
              case Success(r) => assert(r =~ br)
              case Failure(_) =>
                assert(
                  !(S16_m2.Min.toBigInt <= br && br <= S16_m2.Max.toBigInt))
            }
          }
        }
      }

      * - {
        for ((_, op1, op2) <- scala.List[(Predef.String,
                                    S16_m2 => S16_m2 => S16_m2,
                                    Short => Int => Int)]((">>", _.>>, _.>>),
                                                          (">>>", _.>>>, _.>>>),
                                                          ("*", _.<<, _.<<))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            val m = rand()
            val br = op2(n)(m).toShort.toInt
            Try(op1(S16_m2(n))(S16_m2(m)).toBigInt.toShort) match {
              case Success(r) => assert(r =~ br)
              case Failure(_) =>
                assert(
                  !(S16_m2.Min.toBigInt <= br && br <= S16_m2.Max.toBigInt))
            }
          }
        }
      }

      * - {
        for ((_, op1, op2) <- scala.List[(Predef.String,
                                    S16_m2 => S16_m2 => B,
                                    Short => Short => scala.Boolean)](
               (">", _.>, _.>),
               (">=", _.>=, _.>=),
               ("<", _.<, _.<),
               ("<=", _.<=, _.<=),
               ("==", _.==, _.==),
               ("!=", _.!=, _.!=))) {
          for (_ <- 0 until numOfRandomTests) {
            val n = rand()
            val m = rand()
            assert(op1(S16_m2(n))(S16_m2(m)).value =~ op2(n)(m))
          }
        }
      }

    }
  }
}
