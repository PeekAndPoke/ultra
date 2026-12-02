package io.peekandpoke.monko

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe

class MonkoDriverSpec : FreeSpec() {

    init {
        "FindQueryBuilder.page" - {

            "page 1 should skip 0" {
                val builder = MonkoDriver.FindQueryBuilder()
                builder.page(page = 1, epp = 10)

                builder.print().let {
                    it.contains("\"skip\": 0") shouldBe true
                    it.contains("\"limit\": 10") shouldBe true
                }
            }

            "page 2 with epp 10 should skip 10" {
                val builder = MonkoDriver.FindQueryBuilder()
                builder.page(page = 2, epp = 10)

                builder.print().let {
                    it.contains("\"skip\": 10") shouldBe true
                    it.contains("\"limit\": 10") shouldBe true
                }
            }

            "page 3 with epp 5 should skip 10" {
                val builder = MonkoDriver.FindQueryBuilder()
                builder.page(page = 3, epp = 5)

                builder.print().let {
                    it.contains("\"skip\": 10") shouldBe true
                    it.contains("\"limit\": 5") shouldBe true
                }
            }

            "page 0 should be clamped to skip 0" {
                val builder = MonkoDriver.FindQueryBuilder()
                builder.page(page = 0, epp = 10)

                builder.print().let {
                    it.contains("\"skip\": 0") shouldBe true
                    it.contains("\"limit\": 10") shouldBe true
                }
            }

            "negative page should be clamped to skip 0" {
                val builder = MonkoDriver.FindQueryBuilder()
                builder.page(page = -5, epp = 10)

                builder.print().let {
                    it.contains("\"skip\": 0") shouldBe true
                    it.contains("\"limit\": 10") shouldBe true
                }
            }
        }
    }
}
