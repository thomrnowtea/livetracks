package com.thomrnowtea.livetracks.data

import com.thomrnowtea.livetracks.domain.Project
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FileProjectRepositoryTest {
    @Test
    fun `valid backup is recovered when the primary library is corrupt`() = runBlocking {
        val directory = Files.createTempDirectory("livetracks-project-recovery").toFile()
        try {
            val target = directory.resolve("library.ltdata")
            val repository = FileProjectRepository(target)
            val original = listOf(Project("original", "Original"))
            repository.replaceProjects(original)
            repository.replaceProjects(listOf(Project("new", "New")))
            target.writeText("corrupt", Charsets.UTF_8)

            assertEquals(original, repository.getProjects())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `complete temporary library wins after an interrupted atomic replace`() = runBlocking {
        val directory = Files.createTempDirectory("livetracks-project-pending").toFile()
        try {
            val target = directory.resolve("library.ltdata")
            val repository = FileProjectRepository(target)
            repository.replaceProjects(listOf(Project("old", "Old")))
            val pending = listOf(Project("pending", "Pending"))
            directory.resolve("library.ltdata.tmp").writeText(ProjectStoreCodec().encode(pending), Charsets.UTF_8)

            assertEquals(pending, repository.getProjects())
        } finally {
            directory.deleteRecursively()
        }
    }
}
