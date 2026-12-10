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

class ZTest extends TestSuite {

  val numOfRandomTests = 10000

  val x: Z = Z.random

  val tests = Tests {

    * - assert(x.toIndex =~ x)

    * - assert(!x.isBitVector)

    * - assert(!x.hasMin)

    * - assert(!x.hasMax)

    * - assert(x.isSigned)

    * - assert(x.Index =~ z"0")

    * - assert(x.Name =~ "Z")

    * - assert(x.decrease.increase =~ x)

    * - {
      val s = IS[Z, Z](1, 2)
      assert(s.firstIndex == 0 & s.lastIndex == 1)
    }

    * - {
      val s = MS[Z, Z](1)
      assert(s.firstIndex == 0 & s.lastIndex == 0)
    }

    def rand(): scala.BigInt = Z.random.toBigInt

    * - {
      // Boundary products through all three multiplication overloads, against BigInt.  A nonzero
      // product that is a multiple of 2^64 (e.g. 2^32 * 2^32, MIN * MIN, MIN * 2) wraps to 0 as a
      // Long and must still be promoted.
      val longs = scala.List(scala.Long.MinValue, scala.Long.MinValue + 1, -(1L << 62), -4294967296L, -65536L,
        -3L, -2L, -1L, 0L, 1L, 2L, 3L, 65536L, 4294967296L, 1L << 62, scala.Long.MaxValue - 1, scala.Long.MaxValue)
      for (a <- longs; b <- longs) {
        val expected = scala.BigInt(a) * scala.BigInt(b)
        val zz = (Z(a) * Z(b)).toBigInt
        val zl = Z.MP.*(Z(a), b).toBigInt
        val lz = Z.MP.*(a, Z(b)).toBigInt
        assert(zz == expected, s"Failed for '$a * $b' (Z, Z); expected=$expected, result=$zz")
        assert(zl == expected, s"Failed for '$a * $b' (Z, Long); expected=$expected, result=$zl")
        assert(lz == expected, s"Failed for '$a * $b' (Long, Z); expected=$expected, result=$lz")
      }
      // operands outside Long
      val bigs = scala.List(scala.BigInt(2).pow(64), -scala.BigInt(2).pow(64), scala.BigInt(2).pow(63), scala.BigInt(2).pow(100) + 1)
      for (a <- bigs; b <- bigs ++ longs.map(scala.BigInt(_))) {
        val expected = a * b
        assert((Z(a) * Z(b)).toBigInt == expected, s"Failed for '$a * $b'")
        assert((Z(b) * Z(a)).toBigInt == expected, s"Failed for '$b * $a'")
      }
      // operands beyond Long through the mixed overloads, both orders (their BigInt branches)
      for (a <- bigs; b <- longs) {
        val expected = a * scala.BigInt(b)
        val zl = Z.MP.*(Z(a), b).toBigInt
        val lz = Z.MP.*(b, Z(a)).toBigInt
        assert(zl == expected, s"Failed for '$a * $b' (Z, Long); expected=$expected, result=$zl")
        assert(lz == expected, s"Failed for '$b * $a' (Long, Z); expected=$expected, result=$lz")
      }
    }

    * - {
      for ((op, op1, op2) <- scala.List[
             (Predef.String,
              Z => Z => Z,
              scala.BigInt => scala.BigInt => scala.BigInt)](("+", _.+, _.+),
                                                             ("-", _.-, _.-),
                                                             ("*", _.*, _.*),
                                                             ("/", _./, _./),
                                                             ("%", _.%, _.%))) {
        for (_ <- 0 until numOfRandomTests) {
          val n = rand()
          var m = rand()
          while (m == 0 && (op == "/" || op == "%")) m = rand()
          val expected = op2(n)(m)
          val result = op1(Z(n))(Z(m)).toBigInt
          assert(result == expected, s"Failed for '$n $op $m'; expected=$expected, result=$result")
        }
      }
    }

    * - {
      for ((op, op1, op2) <- scala.List[
             (Predef.String,
              Z => Z => B,
              scala.BigInt => scala.BigInt => scala.Boolean)](
             (">", _.>, _.>),
             (">=", _.>=, _.>=),
             ("<", _.<, _.<),
             ("<=", _.<=, _.<=),
             ("==", _.==, _.==),
             ("!=", _.!=, _.!=))) {
        for (_ <- 0 until numOfRandomTests) {
          val n = rand()
          val m = rand()
          val expected = op2(n)(m)
          val result = op1(Z(n))(Z(m)).value
          assert(result == expected, s"Failed for '$n $op $m'; expected=$expected, result=$result")
        }
      }
    }
  }
}
