/*
 * Copyright (c) 2026. Amarula Solutions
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

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.code.context.ondemand;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.BranchNameKey;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.Project;
import com.googlesource.gerrit.plugins.reviewai.TestBase;
import com.googlesource.gerrit.plugins.reviewai.TestResourceLoader;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.git.GitRepoFiles;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.CodeContextProject;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration.CodeContextSearchScope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class OnDemandCodeContextToolsTest extends TestBase {
  private static final Path BASE_PATH = TestResourceLoader.getTestResourcePath();
  private static final String CONTEXT_FILE = "__files/openai/contextPatchOriginal.py";
  private static final String SMALL_TREE_FILE = "__files/ondemand/treeSmall.txt";
  private static final String LARGE_TREE_FILE = "__files/ondemand/treeLarge.txt";

  @Mock private Configuration config;
  @Mock private GitRepoFiles gitRepoFiles;

  private GerritChange change;
  private OnDemandCodeContextTools tools;

  @Before
  public void setUp() {
    change = getGerritChange();
    tools = new OnDemandCodeContextTools(config, change, gitRepoFiles);
  }

  @Test
  public void getContentReportsBinaryFilesWithoutContent() throws Exception {
    when(gitRepoFiles.getPatchSetFileForTool(change, "loader.stldr"))
        .thenReturn(new GitRepoFiles.ToolFileContent("", 524288, true, false));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    assertEquals(
        "BINARY FILE (524288 bytes): content not shown. Review its role from the files that use"
            + " it.",
        tools.execute("get_content", "{\"file_path\":\"loader.stldr\"}"));
  }

  @Test
  public void getContentReturnsChangedFilesWhoseContextWasShortened() throws Exception {
    when(config.getPatchFullFileMaxBytes()).thenReturn(64 * 1024);
    when(config.getEnabledFileExtensions()).thenReturn(List.of("py"));
    when(gitRepoFiles.getPatchSetFileForTool(change, "stats/demo.py"))
        .thenReturn(new GitRepoFiles.ToolFileContent("print(1)", 40_000, false, false));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("stats/demo.py"));
    tools.withShortenedFiles(Set.of("reviewai-topic-change-0/stats/stats/demo.py"));

    assertEquals("print(1)", tools.execute("get_content", "{\"file_path\":\"stats/demo.py\"}"));
  }

  @Test
  public void getContentPointsToThePatchForChangedFilesShownInFull() throws Exception {
    when(config.getPatchFullFileMaxBytes()).thenReturn(64 * 1024);
    when(config.getEnabledFileExtensions()).thenReturn(List.of("py"));
    when(gitRepoFiles.getPatchSetFileForTool(change, "stats/demo.py"))
        .thenReturn(new GitRepoFiles.ToolFileContent("print(1)", 40_000, false, false));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("stats/demo.py"));

    assertEquals(
        String.format(OnDemandCodeContextTools.SHOWN_IN_FULL, "stats/demo.py"),
        tools.execute("get_content", "{\"file_path\":\"stats/demo.py\"}"));
  }

  @Test
  public void getContentReturnsChangedFilesAboveTheFullFileLimit() throws Exception {
    when(config.getPatchFullFileMaxBytes()).thenReturn(1024);
    when(gitRepoFiles.getPatchSetFileForTool(change, "stats/demo.py"))
        .thenReturn(new GitRepoFiles.ToolFileContent("print(1)", 40_000, false, false));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("stats/demo.py"));

    assertEquals("print(1)", tools.execute("get_content", "{\"file_path\":\"stats/demo.py\"}"));
  }

  @Test
  public void getContentReturnsChangedFilesTheExtensionFilterLeftOutOfThePatch() throws Exception {
    when(config.getPatchFullFileMaxBytes()).thenReturn(64 * 1024);
    when(config.getEnabledFileExtensions()).thenReturn(List.of("py"));
    when(gitRepoFiles.getPatchSetFileForTool(change, "data.json"))
        .thenReturn(new GitRepoFiles.ToolFileContent("{}", 2, false, false));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("data.json"));

    assertEquals("{}", tools.execute("get_content", "{\"file_path\":\"data.json\"}"));
  }

  @Test
  public void getContentSaysWhenAFileIsCut() throws Exception {
    when(gitRepoFiles.getPatchSetFileForTool(change, "big.c"))
        .thenReturn(new GitRepoFiles.ToolFileContent("int a;", 300 * 1024, false, true));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    String output = tools.execute("get_content", "{\"file_path\":\"big.c\"}");

    assertTrue(output.startsWith("int a;\n\n[File truncated: showing the first 64 KB of 300 KB."));
  }

  @Test
  public void repositoryScopeGrepSearchesTheWholeRepositoryWithBoundedOutput() throws Exception {
    when(config.getCodeContextSearchScope()).thenReturn(CodeContextSearchScope.REPOSITORY);
    tools = new OnDemandCodeContextTools(config, change, gitRepoFiles);
    when(gitRepoFiles.grepPatchSetRepository(config, change, "", List.of("def upsert"), 0))
        .thenReturn(
            Map.of(
                "def upsert",
                new GitRepoFiles.BoundedGrep(
                    List.of("lib/db.py:103: def upsert(cur):"), 4, false)));

    String output = tools.execute("grep", "{\"string\":\"def upsert\"}");

    assertEquals(
        "lib/db.py:103: def upsert(cur):\n[4 more matches not shown: at most 30 matches, 5 per"
            + " file. Narrow the search with a longer string or a `path`.]",
        output);
    verify(gitRepoFiles, never()).getPatchSetChangedFiles(change);
  }

  @Test
  public void repositoryScopeGrepReportsNoMatch() throws Exception {
    when(config.getCodeContextSearchScope()).thenReturn(CodeContextSearchScope.REPOSITORY);
    tools = new OnDemandCodeContextTools(config, change, gitRepoFiles);
    when(gitRepoFiles.grepPatchSetRepository(config, change, "src", List.of("missing"), 0))
        .thenReturn(Map.of("missing", new GitRepoFiles.BoundedGrep(List.of(), 0, false)));

    assertTrue(
        tools
            .execute("grep", "{\"string\":\"missing\",\"path\":\"src\"}")
            .startsWith("No match in the repository at this patch set"));
  }

  @Test
  public void repositoryScopeGrepWithAMemberPathSearchesOnlyThatMember() throws Exception {
    when(config.getCodeContextSearchScope()).thenReturn(CodeContextSearchScope.REPOSITORY);
    GerritChange coreLibs = getGerritChange();
    tools =
        new OnDemandCodeContextTools(
            config, change, gitRepoFiles, Map.of("reviewai-topic-change-2/core-libs/", coreLibs));
    when(gitRepoFiles.grepPatchSetRepository(config, coreLibs, "src", List.of("span"), 0))
        .thenReturn(
            Map.of("span", new GitRepoFiles.BoundedGrep(List.of("src/span.h:1: span"), 0, false)));

    assertEquals(
        "reviewai-topic-change-2/core-libs/src/span.h:1: span",
        tools.execute(
            "grep", "{\"string\":\"span\",\"path\":\"reviewai-topic-change-2/core-libs/src\"}"));
    verify(gitRepoFiles, never()).grepPatchSetRepository(config, change, "", List.of("span"), 0);
  }

  @Test
  public void grepAnswersSeveralStringsInOneCallWithContext() throws Exception {
    when(config.getCodeContextSearchScope()).thenReturn(CodeContextSearchScope.REPOSITORY);
    tools = new OnDemandCodeContextTools(config, change, gitRepoFiles);
    when(gitRepoFiles.grepPatchSetRepository(config, change, "src", List.of("open(", "close("), 2))
        .thenReturn(
            Map.of(
                "open(",
                new GitRepoFiles.BoundedGrep(List.of("src/a.c:2: open(p);"), 0, false),
                "close(",
                new GitRepoFiles.BoundedGrep(List.of(), 0, false)));

    String output =
        tools.execute(
            "grep",
            "{\"strings\":[\"open(\",\"close(\",\"open(\",\"\"],\"path\":\"src\",\"context\":2}");

    assertTrue(output, output.startsWith("## open(\nsrc/a.c:2: open(p);\n\n## close(\nNo match"));
  }

  @Test
  public void getContentReturnsSeveralFilesAndRangesWithLineNumbers() throws Exception {
    String longFile =
        "static int first(void)\n{\n"
            + "\tx();\n".repeat(400)
            + "}\nint second(int a)\n{\n}\nint declared(void);\n";
    mockFile("long.c", longFile);
    mockFile("short.h", "#define A 1\n#define B 2\n");
    when(gitRepoFiles.getPatchSetFileForTool(
            change, "missing.c", GitRepoFiles.CONTEXT_MAX_FILE_BYTES))
        .thenThrow(new java.io.FileNotFoundException("missing.c"));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("long.c"));

    String output =
        tools.execute(
            "get_content",
            "{\"files\":[{\"path\":\"short.h\"},{\"path\":\"long.c\",\"start_line\":404,\"end_line\":405},"
                + "{\"path\":\"missing.c\"},{\"path\":\"long.c\"}]}");

    assertTrue(
        output,
        output.startsWith(
            "## short.h lines 1-2 of 2 (not changed by this patch set)\n1 #define A 1\n2 #define B 2"
                + "\n\n## long.c lines 404-405 of 407\n404 int second(int a)\n405 {\n\n"
                + "## missing.c\nNo such file."));
    assertTrue(output, output.contains("## long.c lines 1-60 of 407\n1 static int first(void)"));
    assertTrue(
        output,
        output.endsWith("Definitions:]\n1: static int first(void)\n404: int second(int a)"));
    assertEquals(List.of("short.h"), OnDemandCodeContextTools.wholeFilePaths(output));
  }

  @Test
  public void getContentBoundsRangesAndTheWholeOutput() throws Exception {
    mockFile("big.c", ("x".repeat(100) + "\n").repeat(3000));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    String range =
        tools.execute("get_content", "{\"files\":[{\"path\":\"big.c\",\"start_line\":2900}]}");
    String many =
        tools.execute(
            "get_content",
            "{\"files\":["
                + "{\"path\":\"big.c\",\"start_line\":1,\"end_line\":3000},".repeat(3)
                + "{\"path\":\"big.c\",\"end_line\":5}]}");

    assertTrue(range, range.startsWith("## big.c lines 2900-3000 of 3000\n"));
    assertTrue(many.contains("## big.c lines 1-400 of 3000\n"));
    assertTrue(many.length() < GitRepoFiles.TOOL_MAX_FILE_BYTES + 200);
    assertTrue(many, many.contains("[Output limit of 64 KB reached. Not shown: big.c"));
  }

  private void mockFile(String path, String text) throws Exception {
    when(gitRepoFiles.getPatchSetFileForTool(change, path, GitRepoFiles.CONTEXT_MAX_FILE_BYTES))
        .thenReturn(new GitRepoFiles.ToolFileContent(text, text.length(), false, false));
  }

  @Test
  public void repositoryScopeTreeIsNotLimitedToChangedFiles() throws Exception {
    when(config.getCodeContextSearchScope()).thenReturn(CodeContextSearchScope.REPOSITORY);
    tools = new OnDemandCodeContextTools(config, change, gitRepoFiles);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null))
        .thenReturn(List.of("changed.py", "pre_existing.py"));

    assertEquals("changed.py\npre_existing.py", tools.execute("tree", "{}"));
    verify(gitRepoFiles, never()).getPatchSetChangedFiles(change);
  }

  private static GitRepoFiles.ToolFileContent text(String content) {
    return new GitRepoFiles.ToolFileContent(content, content.length(), false, false);
  }

  @Test
  public void treeReturnsRepositoryPathsFromSubdir() throws Exception {
    List<String> paths = readTestFileLines(SMALL_TREE_FILE);
    when(gitRepoFiles.getPatchSetFileTree(config, change, "src")).thenReturn(paths);
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    String output = tools.execute("tree", "{\"subdir\":\"src\"}");

    assertEquals(String.join("\n", paths), output);
  }

  @Test
  public void treeCompressesLargeRepositoryPaths() throws Exception {
    when(gitRepoFiles.getPatchSetFileTree(config, change, null))
        .thenReturn(readTestFileLines(LARGE_TREE_FILE));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    String output = tools.execute("tree", "{}");

    assertEquals("docs/README.md\nsrc/...", output);
    assertTrue(output.length() <= TreeOutputCompressor.DEFAULT_MAX_LENGTH);
  }

  @Test
  public void getContentReturnsFileContentFromProjectRoot() throws Exception {
    String content = readTestFile(CONTEXT_FILE);
    when(gitRepoFiles.getPatchSetFileForTool(change, "context.py")).thenReturn(text(content));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    String output = tools.execute("get_content", "{\"file_path\":\"context.py\"}");

    assertEquals(content, output);
  }

  @Test
  public void getContentRejectsVirtualCommitMessagePaths() {
    assertEquals(
        "CONTEXT NOT PROVIDED", tools.execute("get_content", "{\"file_path\":\"COMMIT_MSG\"}"));
    assertEquals(
        "CONTEXT NOT PROVIDED", tools.execute("get_content", "{\"file_path\":\"/COMMIT_MSG\"}"));
    assertEquals(
        "CONTEXT NOT PROVIDED",
        tools.execute("get_content", "{\"file_path\":\"reviewai-topic-change-1/COMMIT_MSG\"}"));
    verifyNoInteractions(gitRepoFiles);
  }

  @Test
  public void getContentAllowsCommitMessageFilenameInRepositorySubdirectory() throws Exception {
    String content = readTestFile(CONTEXT_FILE);
    when(gitRepoFiles.getPatchSetFileForTool(change, "docs/COMMIT_MSG")).thenReturn(text(content));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    String output = tools.execute("get_content", "{\"file_path\":\"docs/COMMIT_MSG\"}");

    assertEquals(content, output);
  }

  @Test
  public void grepReturnsMatches() throws Exception {
    String firstLine = readTestFile(CONTEXT_FILE).split("\\R", 2)[0];
    String match = "context.py:1: " + firstLine;
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);
    when(gitRepoFiles.grepPatchSet(config, change, "typing", null)).thenReturn(List.of(match));

    String output = tools.execute("grep", "{\"string\":\"typing\"}");

    assertEquals(match, output);
  }

  @Test
  public void treeFiltersToChangedFiles() throws Exception {
    when(gitRepoFiles.getPatchSetFileTree(config, change, null))
        .thenReturn(List.of("changed.py", "pre_existing.py"));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("changed.py"));

    String output = tools.execute("tree", "{}");

    assertEquals("changed.py", output);
  }

  @Test
  public void getContentMarksPreexistingFiles() throws Exception {
    String content = readTestFile(CONTEXT_FILE);
    when(gitRepoFiles.getPatchSetFileForTool(change, "context.py")).thenReturn(text(content));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("changed.py"));

    String output = tools.execute("get_content", "{\"file_path\":\"context.py\"}");

    assertTrue(output.startsWith("NOTE: This file is pre-existing repository context"));
    assertTrue(output.endsWith(content));
  }

  @Test
  public void emptyGrepAndTreeExplainTheirScope() throws Exception {
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("changed.py"));
    when(gitRepoFiles.grepPatchSet(config, change, "def upsert", Set.of("changed.py")))
        .thenReturn(List.of());
    when(gitRepoFiles.getPatchSetFileTree(config, change, "lib")).thenReturn(List.of("lib/db.py"));

    assertTrue(
        tools
            .execute("grep", "{\"string\":\"def upsert\"}")
            .startsWith("No match. grep and tree only cover the files changed by this patch set"));
    assertTrue(
        tools
            .execute("tree", "{\"subdir\":\"lib\"}")
            .startsWith("No files. tree only lists the files changed by this patch set"));
  }

  @Test
  public void grepFiltersToChangedFiles() throws Exception {
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("changed.py"));
    when(gitRepoFiles.grepPatchSet(config, change, "typing", Set.of("changed.py")))
        .thenReturn(List.of("changed.py:1: match"));

    String output = tools.execute("grep", "{\"string\":\"typing\"}");

    assertEquals("changed.py:1: match", output);
  }

  @Test
  public void grepPreservesColonInChangedFilePath() throws Exception {
    String match = "schemas/v1:beta.py:1: match";
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("schemas/v1:beta.py"));
    when(gitRepoFiles.grepPatchSet(config, change, "typing", Set.of("schemas/v1:beta.py")))
        .thenReturn(List.of(match));

    String output = tools.execute("grep", "{\"string\":\"typing\"}");

    assertEquals(match, output);
  }

  @Test
  public void prefixedPathsResolveToReviewGroupMemberRepository() throws Exception {
    GerritChange coreLibs = reviewGroupMember("core-libs", 11);
    OnDemandCodeContextTools groupTools = reviewGroupTools(coreLibs);
    when(gitRepoFiles.getPatchSetFileForTool(coreLibs, "src/span.h")).thenReturn(text("span"));
    when(gitRepoFiles.getPatchSetChangedFiles(coreLibs)).thenReturn(Set.of("src/span.h"));

    String output =
        groupTools.execute(
            "get_content", "{\"file_path\":\"reviewai-topic-change-1/core-libs/src/span.h\"}");

    assertEquals("span", output);
  }

  @Test
  public void unprefixedPathsResolveToPrimaryChangeInReviewGroup() throws Exception {
    OnDemandCodeContextTools groupTools = reviewGroupTools(reviewGroupMember("core-libs", 11));
    when(gitRepoFiles.getPatchSetFileForTool(change, "context.py")).thenReturn(text("primary"));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    assertEquals("primary", groupTools.execute("get_content", "{\"file_path\":\"context.py\"}"));
  }

  @Test
  public void treeOfReviewGroupMemberIsReportedWithItsPrefix() throws Exception {
    GerritChange coreLibs = reviewGroupMember("core-libs", 11);
    OnDemandCodeContextTools groupTools = reviewGroupTools(coreLibs);
    when(gitRepoFiles.getPatchSetFileTree(config, coreLibs, "src"))
        .thenReturn(List.of("src/span.h", "src/other.h"));
    when(gitRepoFiles.getPatchSetChangedFiles(coreLibs)).thenReturn(Set.of("src/span.h"));

    String output =
        groupTools.execute("tree", "{\"subdir\":\"reviewai-topic-change-1/core-libs/src\"}");

    assertEquals("reviewai-topic-change-1/core-libs/src/span.h", output);
  }

  @Test
  public void grepSearchesEveryReviewGroupMemberWithPrefixes() throws Exception {
    GerritChange coreLibs = reviewGroupMember("core-libs", 11);
    OnDemandCodeContextTools groupTools = reviewGroupTools(coreLibs);
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(Set.of("main.c"));
    when(gitRepoFiles.getPatchSetChangedFiles(coreLibs)).thenReturn(Set.of("src/span.h"));
    when(gitRepoFiles.grepPatchSet(config, change, "span", Set.of("main.c")))
        .thenReturn(List.of("main.c:3: use_span();"));
    when(gitRepoFiles.grepPatchSet(config, coreLibs, "span", Set.of("src/span.h")))
        .thenReturn(List.of("src/span.h:1: void use_span();"));

    String output = groupTools.execute("grep", "{\"string\":\"span\"}");

    assertEquals(
        "reviewai-topic-change-0/PRIME/main.c:3: use_span();\n"
            + "reviewai-topic-change-1/core-libs/src/span.h:1: void use_span();",
        output);
  }

  @Test
  public void contextProjectPathsResolveToContextRepository() throws Exception {
    OnDemandCodeContextTools contextTools = codeContextTools();
    when(gitRepoFiles.getRepositoryFileContent("platform/libs", "abc123", "include/span.h"))
        .thenReturn("struct span;");

    String output =
        contextTools.execute(
            "get_content", "{\"file_path\":\"reviewai-context/platform/libs/include/span.h\"}");

    assertTrue(output.startsWith("NOTE: This file is from the read-only code context project"));
    assertTrue(output.contains("platform/libs at refs/heads/main"));
    assertTrue(output.endsWith("struct span;"));
  }

  @Test
  public void contextProjectTreeListsRepositoryWithPrefix() throws Exception {
    OnDemandCodeContextTools contextTools = codeContextTools();
    when(gitRepoFiles.getRepositoryFileTree("platform/libs", "abc123", "include"))
        .thenReturn(List.of("include/span.h", "include/vector.h"));

    String output =
        contextTools.execute("tree", "{\"subdir\":\"reviewai-context/platform/libs/include\"}");

    assertEquals(
        "reviewai-context/platform/libs/include/span.h\n"
            + "reviewai-context/platform/libs/include/vector.h",
        output);
  }

  @Test
  public void rootTreeListsContextProjects() throws Exception {
    OnDemandCodeContextTools contextTools = codeContextTools();
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of("main.c"));
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    assertEquals("main.c\nreviewai-context/platform/libs/...", contextTools.execute("tree", "{}"));
  }

  @Test
  public void grepWithContextProjectPathSearchesContextRepository() throws Exception {
    OnDemandCodeContextTools contextTools = codeContextTools();
    when(gitRepoFiles.grepRepository("platform/libs", "abc123", "include", "span"))
        .thenReturn(List.of("include/span.h:1: struct span;"));

    String output =
        contextTools.execute(
            "grep", "{\"string\":\"span\",\"path\":\"reviewai-context/platform/libs/include\"}");

    assertEquals("reviewai-context/platform/libs/include/span.h:1: struct span;", output);
    verify(gitRepoFiles, never()).grepPatchSet(any(), any(), any(), any());
  }

  @Test
  public void unsupportedToolReturnsEmptyOutput() {
    assertEquals("", tools.execute("get_context", "{}"));
  }

  private OnDemandCodeContextTools codeContextTools() {
    return new OnDemandCodeContextTools(
        config,
        change,
        gitRepoFiles,
        Map.of(),
        List.of(new CodeContextProject("platform/libs", "refs/heads/main", "abc123")));
  }

  private OnDemandCodeContextTools reviewGroupTools(GerritChange member) {
    Map<String, GerritChange> changesByPrefix = new LinkedHashMap<>();
    changesByPrefix.put("reviewai-topic-change-0/PRIME/", change);
    changesByPrefix.put("reviewai-topic-change-1/" + member.getProjectName() + "/", member);
    return new OnDemandCodeContextTools(config, change, gitRepoFiles, changesByPrefix);
  }

  private static GerritChange reviewGroupMember(String project, int number) {
    GerritChange member =
        new GerritChange(
            Project.nameKey(project),
            BranchNameKey.create(Project.nameKey(project), "master"),
            Change.key("I" + number));
    member.setChangeNumber(number);
    member.setPatchSetNumber(1);
    return member;
  }

  private String readTestFile(String filename) throws Exception {
    return Files.readString(BASE_PATH.resolve(filename));
  }

  private List<String> readTestFileLines(String filename) throws Exception {
    return Files.readAllLines(BASE_PATH.resolve(filename));
  }
}
