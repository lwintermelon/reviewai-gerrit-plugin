/*
 * Copyright (c) 2026. The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit;

import com.google.gerrit.extensions.api.GerritApi;
import com.google.gerrit.extensions.api.changes.ChangeApi;
import com.google.gerrit.extensions.api.changes.Changes;
import com.google.gerrit.extensions.api.changes.FileApi;
import com.google.gerrit.extensions.api.changes.RevisionApi;
import com.google.gerrit.extensions.common.CommitInfo;
import com.google.gerrit.extensions.common.DiffInfo;
import com.google.gerrit.extensions.restapi.BinaryResult;
import com.google.gerrit.server.git.GitRepositoryManager;
import com.googlesource.gerrit.plugins.reviewai.TestBase;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClientPatchSetHelper.filterPatchByEnabledFileExtensions;
import static com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClientPatchSetHelper.matchesDisabledPathPattern;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class GerritClientPatchSetReviewAiTest extends TestBase {
  private static final Path TEST_RESOURCES_PATH = Paths.get("src/test/resources");
  private static final String VERBOSE_RENAME_PATCH_FILE =
      "__files/openai/gerritVerboseRenamePatch.txt";
  private static final String MIXED_EXTENSION_PATCH_FILE =
      "__files/openai/mixedExtensionPatch.txt";
  private static final String MIXED_PATH_PATCH_FILE =
      "__files/openai/mixedPathPatch.txt";
  private static final String CONTEXT_LINES_PATCH_FILE =
      "__files/openai/gerritContextLinesPatch.txt";
  private static final String CONTEXT_PATCH_ORIGINAL_FILE =
      "__files/openai/contextPatchOriginal.py";
  private static final String CONTEXT_PATCH_MODIFIED_FILE =
      "__files/openai/contextPatchModified.py";

  @Mock private Configuration config;
  @Mock private GitRepositoryManager repositoryManager;
  @Mock private GerritApi gerritApi;
  @Mock private Changes changes;
  @Mock private ChangeApi changeApi;
  @Mock private RevisionApi revisionApi;
  @Mock private FileApi fileApi;
  private Path gitDir;

  @Test
  public void getPatchSetUsesCompactGitRenameDiff() throws Exception {
    RevCommit renameCommit = createRenameCommit();
    mockGerritPatch(renameCommit);

    GerritClientPatchSetReviewAi client =
        new GerritClientPatchSetReviewAi(config, repositoryManager);
    String patchSet = client.getPatchSet(new ChangeSetData(1, -1, 1), getGerritChange());

    Assert.assertTrue(patchSet.contains("diff --git a/old_name.py b/new_name.py"));
    Assert.assertTrue(patchSet.contains("similarity index 100%"));
    Assert.assertTrue(patchSet.contains("rename from old_name.py"));
    Assert.assertTrue(patchSet.contains("rename to new_name.py"));
    Assert.assertFalse(patchSet.contains("deleted file mode"));
    Assert.assertFalse(patchSet.contains("new file mode"));
    Assert.assertEquals(List.of("new_name.py"), client.getPatchSetFiles());
  }

  @Test
  public void getPatchSetUsesConfiguredPatchContextLines() throws Exception {
    RevCommit modifyCommit = createModifyCommit();
    mockGerritPatch(modifyCommit, getContextLinesPatch(), "context.py", 0);

    GerritClientPatchSetReviewAi client =
        new GerritClientPatchSetReviewAi(config, repositoryManager);
    String patchSet = client.getPatchSet(new ChangeSetData(1, -1, 1), getGerritChange());

    String[] originalLines = getContextPatchOriginal().split("\\R");
    String[] modifiedLines = getContextPatchModified().split("\\R");
    Assert.assertTrue(patchSet.contains("-" + originalLines[2]));
    Assert.assertTrue(patchSet.contains("+" + modifiedLines[2]));
    Assert.assertFalse(patchSet.contains(" " + originalLines[1]));
    Assert.assertFalse(patchSet.contains(" " + originalLines[3]));
    Assert.assertEquals(List.of("context.py"), client.getPatchSetFiles());
  }

  @Test
  public void getPatchSetExcludesFilesOutsideEnabledExtensions() throws Exception {
    when(config.getGerritApi()).thenReturn(gerritApi);
    when(gerritApi.changes()).thenReturn(changes);
    when(changes.id(PROJECT_NAME.get(), BRANCH_NAME.shortName(), CHANGE_ID.get()))
        .thenReturn(changeApi);
    when(changeApi.current()).thenReturn(revisionApi);
    when(revisionApi.patch()).thenReturn(BinaryResult.create(getMixedExtensionPatch()));
    when(config.getAiReviewCommitMessages()).thenReturn(false);
    when(config.getEnabledFileExtensions()).thenReturn(List.of("py"));

    when(revisionApi.file("allowed.py")).thenReturn(fileApi);
    DiffInfo diffInfo = new DiffInfo();
    diffInfo.content = new ArrayList<>();
    when(fileApi.diff(0)).thenReturn(diffInfo);

    GerritClientPatchSetReviewAi client = new GerritClientPatchSetReviewAi(config);
    String patchSet = client.getPatchSet(new ChangeSetData(1, -1, 1), getGerritChange());

    Assert.assertTrue(patchSet.contains("diff --git a/allowed.py b/allowed.py"));
    Assert.assertFalse(patchSet.contains("diff --git a/ignored.txt b/ignored.txt"));
    Assert.assertFalse(patchSet.contains("ignored change"));
    Assert.assertEquals(List.of("allowed.py"), client.getPatchSetFiles());
  }

  @Test
  public void matchesDisabledPathPatternReturnsTrueForPathPrefixMatch() {
    // Directory at repo root
    Assert.assertTrue(matchesDisabledPathPattern("gen/generated.py", List.of("gen/")));
    Assert.assertTrue(matchesDisabledPathPattern("gen/subdir/file.py", List.of("gen/")));
    // Other directory patterns
    Assert.assertTrue(matchesDisabledPathPattern("src/main.py", List.of("src/")));
    Assert.assertTrue(matchesDisabledPathPattern("generated/File.java", List.of("generated/")));
    // Multi-segment path prefix
    Assert.assertTrue(
        matchesDisabledPathPattern("apps/tnasonline/ent/File.java", List.of("apps/tnasonline/ent/")));
  }

  @Test
  public void matchesDisabledPathPatternReturnsFalseForNoPathPrefixMatch() {
    // Not at path start
    Assert.assertFalse(matchesDisabledPathPattern("src/gen/File.java", List.of("gen/")));
    Assert.assertFalse(matchesDisabledPathPattern("deep/nested/gen/sub/File.java", List.of("gen/")));
    Assert.assertFalse(matchesDisabledPathPattern("prefix/apps/tnasonline/ent/File.java", List.of("apps/tnasonline/ent/")));
    // Completely different path
    Assert.assertFalse(matchesDisabledPathPattern("src/main.py", List.of("gen/")));
    // File without directory prefix
    Assert.assertFalse(matchesDisabledPathPattern("gen.py", List.of("gen/")));
    // Not a directory boundary
    Assert.assertFalse(matchesDisabledPathPattern("generate/File.java", List.of("gen/")));
    // Multi-segment: entity ≠ ent
    Assert.assertFalse(
        matchesDisabledPathPattern("apps/tnasonline/entity/File.java", List.of("apps/tnasonline/ent/")));
  }

  @Test
  public void matchesDisabledPathPatternHandlesEmptyAndNullPatterns() {
    Assert.assertFalse(matchesDisabledPathPattern("gen/file.py", List.of()));
    Assert.assertFalse(matchesDisabledPathPattern("gen/file.py", null));
    Assert.assertFalse(matchesDisabledPathPattern("gen/file.py", List.of("")));
  }

  @Test
  public void getPatchSetExcludesFilesMatchingDisabledPathPatterns() throws Exception {
    when(config.getGerritApi()).thenReturn(gerritApi);
    when(gerritApi.changes()).thenReturn(changes);
    when(changes.id(PROJECT_NAME.get(), BRANCH_NAME.shortName(), CHANGE_ID.get()))
        .thenReturn(changeApi);
    when(changeApi.current()).thenReturn(revisionApi);
    when(revisionApi.patch()).thenReturn(BinaryResult.create(getMixedPathPatch()));
    when(config.getAiReviewCommitMessages()).thenReturn(false);
    when(config.getEnabledFileExtensions()).thenReturn(List.of("py"));
    when(config.getDisabledPathPatterns()).thenReturn(List.of("gen/"));

    when(revisionApi.file("src/main.py")).thenReturn(fileApi);
    DiffInfo diffInfo = new DiffInfo();
    diffInfo.content = new ArrayList<>();
    when(fileApi.diff(0)).thenReturn(diffInfo);

    GerritClientPatchSetReviewAi client = new GerritClientPatchSetReviewAi(config);
    String patchSet = client.getPatchSet(new ChangeSetData(1, -1, 1), getGerritChange());

    // Files under gen/ should be excluded despite having .py extension
    Assert.assertFalse(patchSet.contains("diff --git a/gen/generated.py b/gen/generated.py"));
    Assert.assertFalse(patchSet.contains("old generated"));
    Assert.assertFalse(patchSet.contains("diff --git a/gen/subdir/also_generated.py b/gen/subdir/also_generated.py"));
    // File outside gen/ with matching extension should still be included
    Assert.assertTrue(patchSet.contains("diff --git a/src/main.py b/src/main.py"));
    Assert.assertTrue(patchSet.contains("old main"));
    Assert.assertEquals(List.of("src/main.py"), client.getPatchSetFiles());
  }

  @Test
  public void filterPatchByEnabledFileExtensionsExcludesDisabledPathPatterns() throws Exception {
    String patch = getMixedPathPatch();
    List<String> enabledExtensions = List.of("py");
    List<String> disabledPaths = List.of("gen/");

    String filtered = filterPatchByEnabledFileExtensions(patch, enabledExtensions, disabledPaths);

    // Files under gen/ should be stripped
    Assert.assertFalse(filtered.contains("gen/generated.py"));
    Assert.assertFalse(filtered.contains("gen/subdir/also_generated.py"));
    // src/main.py should be kept
    Assert.assertTrue(filtered.contains("src/main.py"));
    // Non-diff header content after last gen/ section should be preserved
    Assert.assertTrue(filtered.contains("old main"));
  }

  @Test
  public void filterPatchByEnabledFileExtensionsKeepsAllWhenPathPatternsEmpty() throws Exception {
    String patch = getMixedPathPatch();
    List<String> enabledExtensions = List.of("py");
    List<String> disabledPaths = List.of();

    String filtered = filterPatchByEnabledFileExtensions(patch, enabledExtensions, disabledPaths);

    // With no disabled patterns, all .py files should be kept
    Assert.assertTrue(filtered.contains("gen/generated.py"));
    Assert.assertTrue(filtered.contains("gen/subdir/also_generated.py"));
    Assert.assertTrue(filtered.contains("src/main.py"));
  }

  private RevCommit createRenameCommit() throws Exception {
    try (Git git = Git.init().setDirectory(tempFolder.newFolder("repo")).call()) {
      gitDir = git.getRepository().getDirectory().toPath();
      Path workTree = git.getRepository().getWorkTree().toPath();

      Files.writeString(workTree.resolve("old_name.py"), "print('same content')\n");
      git.add().addFilepattern("old_name.py").call();
      git.commit().setMessage("Add file").setAuthor("Test", "test@example.com").call();

      Files.move(workTree.resolve("old_name.py"), workTree.resolve("new_name.py"));
      git.rm().addFilepattern("old_name.py").call();
      git.add().addFilepattern("new_name.py").call();
      return git.commit().setMessage("Rename file").setAuthor("Test", "test@example.com").call();
    }
  }

  private RevCommit createModifyCommit() throws Exception {
    try (Git git = Git.init().setDirectory(tempFolder.newFolder("repo")).call()) {
      gitDir = git.getRepository().getDirectory().toPath();
      Path workTree = git.getRepository().getWorkTree().toPath();

      Files.writeString(workTree.resolve("context.py"), getContextPatchOriginal());
      git.add().addFilepattern("context.py").call();
      git.commit().setMessage("Add context file").setAuthor("Test", "test@example.com").call();

      Files.writeString(workTree.resolve("context.py"), getContextPatchModified());
      git.add().addFilepattern("context.py").call();
      return git.commit()
          .setMessage("Modify context file")
          .setAuthor("Test", "test@example.com")
          .call();
    }
  }

  private void mockGerritPatch(RevCommit renameCommit) throws Exception {
    mockGerritPatch(renameCommit, getVerboseRenamePatch(), "new_name.py", 3);
  }

  private void mockGerritPatch(
      RevCommit commit, String formattedPatch, String fileName, int patchContextLines)
      throws Exception {
    when(config.getGerritApi()).thenReturn(gerritApi);
    when(gerritApi.changes()).thenReturn(changes);
    when(changes.id(PROJECT_NAME.get(), BRANCH_NAME.shortName(), CHANGE_ID.get()))
        .thenReturn(changeApi);
    when(changeApi.current()).thenReturn(revisionApi);
    when(revisionApi.patch()).thenReturn(BinaryResult.create(formattedPatch));

    CommitInfo commitInfo = new CommitInfo();
    commitInfo.commit = commit.getName();
    when(revisionApi.commit(false)).thenReturn(commitInfo);

    when(repositoryManager.openRepository(any()))
        .thenAnswer(
            invocation ->
                new FileRepositoryBuilder().setGitDir(gitDir.toFile()).setMustExist(true).build());

    when(config.getEnabledFileExtensions()).thenReturn(List.of("py"));
    when(config.getPatchContextLines()).thenReturn(patchContextLines);
    when(revisionApi.file(fileName)).thenReturn(fileApi);
    DiffInfo diffInfo = new DiffInfo();
    diffInfo.content = new ArrayList<>();
    when(fileApi.diff(0)).thenReturn(diffInfo);
  }

  private String getVerboseRenamePatch() throws Exception {
    return Files.readString(TEST_RESOURCES_PATH.resolve(VERBOSE_RENAME_PATCH_FILE));
  }

  private String getMixedExtensionPatch() throws Exception {
    return Files.readString(TEST_RESOURCES_PATH.resolve(MIXED_EXTENSION_PATCH_FILE));
  }

  private String getMixedPathPatch() throws Exception {
    return Files.readString(TEST_RESOURCES_PATH.resolve(MIXED_PATH_PATCH_FILE));
  }

  private String getContextLinesPatch() throws Exception {
    return Files.readString(TEST_RESOURCES_PATH.resolve(CONTEXT_LINES_PATCH_FILE));
  }

  private String getContextPatchOriginal() throws Exception {
    return Files.readString(TEST_RESOURCES_PATH.resolve(CONTEXT_PATCH_ORIGINAL_FILE));
  }

  private String getContextPatchModified() throws Exception {
    return Files.readString(TEST_RESOURCES_PATH.resolve(CONTEXT_PATCH_MODIFIED_FILE));
  }
}
