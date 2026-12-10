package io.peekandpoke.ultra.depot.s3

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.depot.domain.DepotItem
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import software.amazon.awssdk.services.s3.S3AsyncClient
import software.amazon.awssdk.services.s3.model.CommonPrefix
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response
import software.amazon.awssdk.services.s3.model.S3Object

/** ULTRA-00164 F4: an S3 listing reads every page and is ordered by name. */
class AwsS3RepositoryListingSpec : StringSpec({

    /** One page of a listing: folders as their prefixes, files as their keys. */
    data class Page(val folders: List<String>, val files: List<String>)

    /** Answers `listObjectsV2` with [pages] in turn, chained by continuation tokens; records every request. */
    class FakeS3(private val pages: List<Page>, private val repeatToken: Boolean = false) {
        val requests = mutableListOf<ListObjectsV2Request>()

        val client = Proxy.newProxyInstance(
            S3AsyncClient::class.java.classLoader,
            arrayOf(S3AsyncClient::class.java),
        ) { proxy, method, args ->
            if (method.declaringClass == Any::class.java) {
                return@newProxyInstance when (method.name) {
                    "equals" -> proxy === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    else -> "FakeS3"
                }
            }

            check(method.name == "listObjectsV2" && args?.singleOrNull() is ListObjectsV2Request) {
                "unexpected S3 call: ${method.name}"
            }

            val request = args!!.single() as ListObjectsV2Request
            requests.add(request)
            // a listing that never ends fails here instead of hanging the suite
            check(requests.size <= 10) { "more than 10 list requests" }

            val index = request.continuationToken()?.removePrefix("page-")?.toInt() ?: 0
            val page = pages[index]
            val last = index == pages.lastIndex

            CompletableFuture.completedFuture(
                ListObjectsV2Response.builder()
                    .commonPrefixes(page.folders.map { CommonPrefix.builder().prefix(it).build() })
                    .contents(page.files.map { S3Object.builder().key(it).build() })
                    .isTruncated(!last)
                    .apply { if (!last) nextContinuationToken(if (repeatToken && index > 0) request.continuationToken() else "page-${index + 1}") }
                    .build()
            )
        } as S3AsyncClient
    }

    fun repoOver(s3: FakeS3) = object : AwsS3Repository<Any>(s3 = s3.client, bucketName = "bucket") {}

    fun List<DepotItem>.described() = map { (if (it is DepotItem.Folder) "dir:" else "") + it.name }

    "every page is read, each request after the first carries the token of the one before" {
        val s3 = FakeS3(
            listOf(
                Page(folders = listOf("docs/a/"), files = listOf("docs/b.txt")),
                Page(folders = emptyList(), files = listOf("docs/c.txt")),
                Page(folders = listOf("docs/d/"), files = emptyList()),
            )
        )

        repoOver(s3).listItems("docs/").described() shouldBe listOf("dir:a", "b.txt", "c.txt", "dir:d")

        s3.requests.map { it.continuationToken() } shouldBe listOf(null, "page-1", "page-2")
        s3.requests.map { it.prefix() }.toSet() shouldBe setOf("docs/")
        s3.requests.map { it.delimiter() }.toSet() shouldBe setOf("/")
    }

    "the listing is in name order, not key order, and not page order" {
        // Keys sort "b-x" < "b/" < "b0"; names sort "b" < "b-x" < "b0"
        val s3 = FakeS3(
            listOf(
                Page(folders = emptyList(), files = listOf("z.txt")),
                Page(folders = listOf("b/"), files = listOf("b-x", "b0", "a.txt")),
            )
        )

        repoOver(s3).listItems("").described() shouldBe listOf("a.txt", "dir:b", "b-x", "b0", "z.txt")
    }

    "a limit takes the first by name, across pages" {
        val s3 = FakeS3(
            listOf(
                Page(folders = emptyList(), files = listOf("b-x")),
                Page(folders = listOf("b/"), files = emptyList()),
            )
        )

        repoOver(s3).listItems("", limit = 1).described() shouldBe listOf("dir:b")
    }

    "the folder itself is not listed as its own entry" {
        val s3 = FakeS3(listOf(Page(folders = listOf("docs/"), files = listOf("docs/", "docs/a.txt"))))

        repoOver(s3).listItems("docs/").described() shouldBe listOf("a.txt")
    }

    "a folder comes before a file of the same name" {
        val s3 = FakeS3(listOf(Page(folders = listOf("x/"), files = listOf("x", "w"))))

        val listed = repoOver(s3).listItems("")

        listed.described() shouldBe listOf("w", "dir:x", "x")
        // ...by the order itself, not by the folders being collected first
        listed.reversed().sortedWith(DepotItem.nameOrder).described() shouldBe listOf("w", "dir:x", "x")
    }

    "a path without a trailing slash lists the folder, not the prefix siblings" {
        val s3 = FakeS3(listOf(Page(folders = listOf("docs/sub/"), files = listOf("docs/", "docs/a.txt"))))
        val repo = repoOver(s3)

        repo.listItems("docs").described() shouldBe repo.listItems("docs/").described()
        repo.listItems("docs").described() shouldBe listOf("a.txt", "dir:sub")

        s3.requests.map { it.prefix() }.toSet() shouldBe setOf("docs/")
    }

    "the root is listed with an empty prefix" {
        val s3 = FakeS3(listOf(Page(folders = listOf("docs/"), files = listOf("a.txt"))))

        repoOver(s3).listItems("").described() shouldBe listOf("a.txt", "dir:docs")
        s3.requests.single().prefix() shouldBe ""
    }

    "a store that repeats its continuation token stops the listing with an error instead of looping" {
        val s3 = FakeS3(
            listOf(Page(emptyList(), listOf("a")), Page(emptyList(), listOf("b")), Page(emptyList(), listOf("c"))),
            repeatToken = true,
        )

        val error = shouldThrow<IllegalStateException> { repoOver(s3).listItems("") }

        error.message shouldBe "S3 bucket 'bucket' returned the same continuation token again while listing ''"
        s3.requests.size shouldBe 2
    }
})
