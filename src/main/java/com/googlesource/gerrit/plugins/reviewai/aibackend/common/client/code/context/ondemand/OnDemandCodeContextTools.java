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

import static com.googlesource.gerrit.plugins.reviewai.utils.GerritUtils.isCommitMessagePath;
import static com.googlesource.gerrit.plugins.reviewai.utils.JsonUtils.getNonBlankString;
import static com.googlesource.gerrit.plugins.reviewai.utils.JsonUtils.getString;
import static com.googlesource.gerrit.plugins.reviewai.utils.StringUtils.cutString;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.ClientBase;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.git.GitRepoFiles;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.CodeContextProject;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration.CodeContextSearchScope;
import com.googlesource.gerrit.plugins.reviewai.utils.FileUtils;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class OnDemandCodeContextTools extends ClientBase {
  public static final String TREE = "tree";
  public static final String GET_CONTENT = "get_content";
  public static final String GREP = "grep";
  public static final Set<String> FUNCTION_NAMES = Set.of(TREE, GET_CONTENT, GREP);

  private static final String CONTEXT_NOT_PROVIDED = "CONTEXT NOT PROVIDED";
  // Without this hint the model retried the same search with small variations until the tool
  // budget ran out.
  private static final String NOT_FOUND_IN_CHANGED_FILES =
      "No match. grep and tree only cover the files changed by this patch set (and the"
          + " reviewai-context/ projects). Don't retry variations of the same search; open other"
          + " files directly with get_content if you know their path.";
  private static final String NO_CHANGED_FILES_BELOW =
      "No files. tree only lists the files changed by this patch set (and the reviewai-context/"
          + " projects), not the whole repository. Open other files directly with get_content if"
          + " you know their path.";
  private static final String PREEXISTING_CONTEXT_MARKER =
      "NOTE: This file is pre-existing repository context and is NOT part of the current change.\n\n";
  private static final String CODE_CONTEXT_PROJECT_MARKER =
      "NOTE: This file is from the read-only code context project %s at %s and is NOT part of the"
          + " current change.\n\n";
  private static final int LOG_MAX_CONTENT_SIZE = 256;
  private static final String NO_MATCH_IN_REPOSITORY =
      "No match in the repository at this patch set (file types excluded from review and"
          + " binary files are not searched).";
  private static final String REPOSITORY_GREP_OMITTED =
      "[%d more matches not shown: at most %d matches, %d per file. Narrow the search with a"
          + " longer string or a `path`.]";
  private static final String REPOSITORY_GREP_FILE_LIMIT =
      "[Search stopped after %d files. Narrow it with a `path`.]";
  static final String SHOWN_IN_FULL =
      "ALREADY IN THE PATCH: %s is changed by this patch set and the patch above shows its whole"
          + " content. Read it there; do not request changed files.";
  private static final String BINARY_FILE =
      "BINARY FILE (%d bytes): content not shown. Review its role from the files that use it.";
  private static final String TRUNCATED_FILE =
      "\n\n[File truncated: showing the first %d KB of %d KB. Use grep with a string from the"
          + " part you need to locate it.]";

  /** Files requested without a range are returned whole up to this many lines. */
  static final int WHOLE_FILE_MAX_LINES = 300;

  /** Lines shown of a longer file, before its function index. */
  static final int LONG_FILE_HEAD_LINES = 60;

  /** Maximum number of lines per requested range. */
  static final int RANGE_MAX_LINES = 400;

  static final int MAX_FILES_PER_CALL = 12;
  static final int MAX_STRINGS_PER_CALL = 10;
  private static final int MAX_LINE_LENGTH = 300;
  private static final int MAX_INDEX_ENTRIES = 120;
  private static final int MAX_INDEX_ENTRY_LENGTH = 110;
  // A top-level definition of C-like code, shell or Python, by its first line
  private static final Pattern DEFINITION =
      Pattern.compile(
          "^(static |(?:[A-Za-z_]\\w*[\\s*]+)+\\w+\\(|def |class | {4}def |\\w+\\(\\) *\\{).*");
  private static final String FILE_HEADER = "## %s lines %d-%d of %d%s";
  private static final Pattern WHOLE_FILE_HEADER =
      Pattern.compile("^## (.+) lines 1-(\\d+) of \\2(?: \\(.*\\))?$", Pattern.MULTILINE);
  private static final String NO_SUCH_FILE = "No such file. Find its path with grep or tree.";
  private static final String FUNCTION_INDEX =
      "[%d lines in total; the rest is not shown. Request the line ranges you need. Definitions:]";
  private static final String OUTPUT_LIMIT =
      "[Output limit of %d KB reached. Not shown: %s. Request smaller ranges.]";

  private final GerritChange change;
  private final CodeContextSearchScope searchScope;
  private final GitRepoFiles gitRepoFiles;
  private final TreeOutputCompressor treeOutputCompressor;
  private final Map<String, GerritChange> reviewGroupChangesByPrefix;
  private final List<CodeContextProject> codeContextProjects;
  private final Map<GerritChange, Optional<Set<String>>> changedFilesByChange = new HashMap<>();
  private Set<String> shortenedFiles = Set.of();

  public OnDemandCodeContextTools(
      Configuration config, GerritChange change, GitRepoFiles gitRepoFiles) {
    this(config, change, gitRepoFiles, Map.of());
  }

  /**
   * Creates the tools for a review whose patch merges several review group members. Paths that
   * start with a member prefix, such as {@code reviewai-topic-change-2/core-libs/}, resolve to that
   * member's repository at its current patch set; other paths resolve to {@code change}.
   */
  public OnDemandCodeContextTools(
      Configuration config,
      GerritChange change,
      GitRepoFiles gitRepoFiles,
      Map<String, GerritChange> reviewGroupChangesByPrefix) {
    this(config, change, gitRepoFiles, reviewGroupChangesByPrefix, List.of());
  }

  /**
   * Creates the tools with read-only code context projects, addressed with paths that start with
   * {@code reviewai-context/<project>/}.
   */
  public OnDemandCodeContextTools(
      Configuration config,
      GerritChange change,
      GitRepoFiles gitRepoFiles,
      Map<String, GerritChange> reviewGroupChangesByPrefix,
      List<CodeContextProject> codeContextProjects) {
    super(config);
    this.codeContextProjects = codeContextProjects == null ? List.of() : codeContextProjects;
    this.change = change;
    CodeContextSearchScope scope = config == null ? null : config.getCodeContextSearchScope();
    this.searchScope = scope == null ? CodeContextSearchScope.CHANGED_FILES : scope;
    this.gitRepoFiles = gitRepoFiles;
    this.treeOutputCompressor = new TreeOutputCompressor();
    this.reviewGroupChangesByPrefix =
        reviewGroupChangesByPrefix == null ? Map.of() : reviewGroupChangesByPrefix;
  }

  /**
   * The changed files whose patch context was shortened to fit patchContextBudgetLines, as their
   * paths appear in the patch. get_content returns them although they are changed and small.
   */
  public OnDemandCodeContextTools withShortenedFiles(Set<String> shortenedFiles) {
    this.shortenedFiles = shortenedFiles == null ? Set.of() : shortenedFiles;
    return this;
  }

  private boolean isShortenedInPatch(String requestedPath, String repositoryPath) {
    return shortenedFiles.contains(requestedPath)
        || shortenedFiles.contains(repositoryPath)
        || shortenedFiles.stream().anyMatch(path -> path.endsWith("/" + repositoryPath));
  }

  private Set<String> changedFiles(GerritChange targetChange) {
    return changedFilesByChange
        .computeIfAbsent(
            targetChange,
            ignored -> {
              try {
                return Optional.ofNullable(gitRepoFiles.getPatchSetChangedFiles(targetChange));
              } catch (Exception e) {
                log.warn(
                    "Could not resolve changed files for change {}; on-demand tools will not be"
                        + " scoped to the change",
                    targetChange.getFullChangeId(),
                    e);
                return Optional.empty();
              }
            })
        .orElse(null);
  }

  public String execute(String toolName, String arguments) {
    if (!FUNCTION_NAMES.contains(toolName)) {
      log.debug("Ignoring unsupported on-demand code context tool: {}", toolName);
      return "";
    }

    log.debug(
        "On-demand code context request for {}: tool={}, arguments={}",
        getChangeId(),
        toolName,
        arguments);
    String response;
    try {
      JsonObject argumentObject = parseArguments(arguments);
      response =
          switch (toolName) {
            case TREE -> tree(getString(argumentObject, "subdir"));
            case GET_CONTENT ->
                argumentObject.has("files")
                    ? getContents(fileRequests(argumentObject.get("files")))
                    : getContent(getString(argumentObject, "file_path"));
            case GREP ->
                argumentObject.has("strings")
                    ? grep(
                        searchStrings(argumentObject.get("strings")),
                        getString(argumentObject, "path"),
                        intValue(argumentObject, "context", 0),
                        grepScope(getNonBlankString(argumentObject, "scope")))
                    : grep(
                        getString(argumentObject, "string"),
                        getString(argumentObject, "path"),
                        grepScope(getNonBlankString(argumentObject, "scope")));
            default -> "";
          };
    } catch (FileNotFoundException e) {
      log.debug("File not found while executing on-demand code context tool {}", toolName, e);
      response = CONTEXT_NOT_PROVIDED;
    } catch (Exception e) {
      log.warn("Error executing on-demand code context tool {}", toolName, e);
      response = CONTEXT_NOT_PROVIDED;
    }
    log.debug(
        "On-demand code context response for {}: tool={}, response={}",
        getChangeId(),
        toolName,
        cutString(response, LOG_MAX_CONTENT_SIZE));
    return response;
  }

  private String tree(String subdir) {
    Optional<ContextPath> contextPath = resolveContextPath(subdir);
    if (contextPath.isPresent()) {
      return contextTree(contextPath.get());
    }
    boolean root = subdir == null || subdir.isBlank();
    String output;
    if (root && !reviewGroupChangesByPrefix.isEmpty()) {
      List<String> paths = new ArrayList<>();
      paths.addAll(treePaths(resolve(subdir)));
      for (Map.Entry<String, GerritChange> member : reviewGroupChangesByPrefix.entrySet()) {
        if (member.getValue() != change) {
          paths.addAll(treePaths(new ResolvedPath(member.getValue(), member.getKey(), "")));
        }
      }
      output = paths.isEmpty() ? "" : treeOutputCompressor.format(paths, subdir);
    } else {
      ResolvedPath resolvedPath = resolve(subdir);
      List<String> paths = treePaths(resolvedPath);
      output =
          paths.isEmpty()
              ? ""
              : treeOutputCompressor.format(
                  paths,
                  resolvedPath.prefix().isEmpty()
                      ? subdir
                      : resolvedPath.prefix() + resolvedPath.path());
    }
    if (root && !codeContextProjects.isEmpty()) {
      List<String> lines = new ArrayList<>();
      if (!output.isEmpty()) {
        lines.add(output);
      }
      codeContextProjects.forEach(project -> lines.add(project.prefix() + "..."));
      output = String.join("\n", lines);
    }
    if (output.isEmpty()) {
      return searchScope == CodeContextSearchScope.REPOSITORY
          ? CONTEXT_NOT_PROVIDED
          : NO_CHANGED_FILES_BELOW;
    }
    return output;
  }

  private String contextTree(ContextPath contextPath) {
    CodeContextProject project = contextPath.project();
    try {
      List<String> paths =
          gitRepoFiles
              .getRepositoryFileTree(project.project(), project.commitId(), contextPath.path())
              .stream()
              .map(path -> project.prefix() + path)
              .toList();
      if (paths.isEmpty()) {
        return CONTEXT_NOT_PROVIDED;
      }
      return treeOutputCompressor.format(paths, project.prefix() + contextPath.path());
    } catch (IOException e) {
      log.warn("Could not list code context project {}", project.project(), e);
      return CONTEXT_NOT_PROVIDED;
    }
  }

  private List<String> treePaths(ResolvedPath resolvedPath) {
    List<String> paths =
        gitRepoFiles.getPatchSetFileTree(config, resolvedPath.change(), resolvedPath.path());
    if (paths == null || paths.isEmpty()) {
      return List.of();
    }
    Set<String> changed =
        searchScope == CodeContextSearchScope.REPOSITORY
            ? null
            : changedFiles(resolvedPath.change());
    if (changed != null) {
      paths = paths.stream().filter(changed::contains).toList();
    }
    return paths.stream().map(path -> resolvedPath.prefix() + path).toList();
  }

  private String getContent(String filePath) throws FileNotFoundException {
    if (filePath == null || filePath.isBlank() || isCommitMessagePath(filePath)) {
      return CONTEXT_NOT_PROVIDED;
    }
    Optional<ContextPath> contextPath = resolveContextPath(filePath);
    if (contextPath.isPresent()) {
      CodeContextProject project = contextPath.get().project();
      if (contextPath.get().path().isEmpty()) {
        return CONTEXT_NOT_PROVIDED;
      }
      return String.format(CODE_CONTEXT_PROJECT_MARKER, project.project(), project.ref())
          + gitRepoFiles.getRepositoryFileContent(
              project.project(), project.commitId(), contextPath.get().path());
    }
    ResolvedPath resolvedPath = resolve(filePath);
    if (resolvedPath.path().isBlank()) {
      return CONTEXT_NOT_PROVIDED;
    }
    GitRepoFiles.ToolFileContent file =
        gitRepoFiles.getPatchSetFileForTool(resolvedPath.change(), resolvedPath.path());
    if (isShownInFullInPatch(resolvedPath, file)
        && !isShortenedInPatch(filePath, resolvedPath.path())) {
      return String.format(SHOWN_IN_FULL, filePath);
    }
    String content;
    if (file.binary()) {
      content = String.format(BINARY_FILE, file.sizeBytes());
    } else if (file.truncated()) {
      content =
          file.text()
              + String.format(
                  TRUNCATED_FILE, GitRepoFiles.TOOL_MAX_FILE_BYTES / 1024, file.sizeBytes() / 1024);
    } else {
      content = file.text();
    }
    Set<String> changed = changedFiles(resolvedPath.change());
    if (changed != null && !changed.contains(resolvedPath.path())) {
      return PREEXISTING_CONTEXT_MARKER + content;
    }
    return content;
  }

  /** One file of a get_content call; {@code start} or {@code end} are 0 when not given. */
  private record FileRequest(String path, int start, int end) {
    boolean hasRange() {
      return start > 0 || end > 0;
    }
  }

  private static List<FileRequest> fileRequests(JsonElement files) {
    List<FileRequest> requests = new ArrayList<>();
    if (files.isJsonArray()) {
      files.getAsJsonArray().forEach(file -> addFileRequest(requests, file));
    } else {
      addFileRequest(requests, files);
    }
    return requests;
  }

  private static void addFileRequest(List<FileRequest> requests, JsonElement file) {
    if (file.isJsonPrimitive()) {
      requests.add(new FileRequest(file.getAsString(), 0, 0));
    } else if (file.isJsonObject()) {
      JsonObject object = file.getAsJsonObject();
      requests.add(
          new FileRequest(
              getString(object, "path"),
              intValue(object, "start_line", 0),
              intValue(object, "end_line", 0)));
    }
  }

  private static List<String> searchStrings(JsonElement strings) {
    List<String> values = new ArrayList<>();
    if (strings.isJsonArray()) {
      strings.getAsJsonArray().forEach(string -> values.add(string.getAsString()));
    } else {
      values.add(strings.getAsString());
    }
    return values.stream()
        .filter(string -> !string.isEmpty())
        .distinct()
        .limit(MAX_STRINGS_PER_CALL)
        .toList();
  }

  private static int intValue(JsonObject object, String name, int defaultValue) {
    JsonElement value = object.get(name);
    if (value == null || !value.isJsonPrimitive()) {
      return defaultValue;
    }
    try {
      return (int) value.getAsDouble();
    } catch (NumberFormatException e) {
      return defaultValue;
    }
  }

  /** Several files, or line ranges of files, with line numbers. */
  private String getContents(List<FileRequest> requests) {
    if (requests.isEmpty()) {
      return CONTEXT_NOT_PROVIDED;
    }
    List<String> parts = new ArrayList<>();
    int length = 0;
    for (int i = 0; i < requests.size(); i++) {
      String part = i < MAX_FILES_PER_CALL ? getContentPart(requests.get(i)) : null;
      if (part == null || length > 0 && length + part.length() > GitRepoFiles.TOOL_MAX_FILE_BYTES) {
        parts.add(
            String.format(
                OUTPUT_LIMIT,
                GitRepoFiles.TOOL_MAX_FILE_BYTES / 1024,
                requests.subList(i, requests.size()).stream()
                    .map(FileRequest::path)
                    .collect(Collectors.joining(", "))));
        break;
      }
      parts.add(part);
      length += part.length();
    }
    return String.join("\n\n", parts);
  }

  private String getContentPart(FileRequest request) {
    String path = request.path();
    if (path == null || path.isBlank() || isCommitMessagePath(path)) {
      return "## " + path + "\n" + CONTEXT_NOT_PROVIDED;
    }
    try {
      String origin = "";
      String text;
      Optional<ContextPath> contextPath = resolveContextPath(path);
      if (contextPath.isPresent()) {
        CodeContextProject project = contextPath.get().project();
        text =
            gitRepoFiles.getRepositoryFileContent(
                project.project(), project.commitId(), contextPath.get().path());
        origin = " (read-only context project, not part of the change)";
      } else {
        ResolvedPath resolvedPath = resolve(path);
        GitRepoFiles.ToolFileContent file =
            gitRepoFiles.getPatchSetFileForTool(
                resolvedPath.change(), resolvedPath.path(), GitRepoFiles.CONTEXT_MAX_FILE_BYTES);
        if (isShownInFullInPatch(resolvedPath, file)
            && !isShortenedInPatch(path, resolvedPath.path())) {
          return String.format(SHOWN_IN_FULL, path);
        }
        if (file.binary()) {
          return "## " + path + "\n" + String.format(BINARY_FILE, file.sizeBytes());
        }
        text = file.text();
        Set<String> changed = changedFiles(resolvedPath.change());
        if (changed != null && !changed.contains(resolvedPath.path())) {
          origin = " (not changed by this patch set)";
        }
      }
      return formatRange(path, text, request, origin);
    } catch (FileNotFoundException e) {
      return "## " + path + "\n" + NO_SUCH_FILE;
    }
  }

  private static String formatRange(String path, String text, FileRequest request, String origin) {
    String[] lines = text.split("\\R", -1);
    int total =
        lines.length > 1 && lines[lines.length - 1].isEmpty() ? lines.length - 1 : lines.length;
    boolean head = !request.hasRange() && total > WHOLE_FILE_MAX_LINES;
    int start = Math.max(1, Math.min(request.start(), total));
    int end;
    if (head) {
      end = LONG_FILE_HEAD_LINES;
    } else if (!request.hasRange()) {
      end = total;
    } else {
      int requestedEnd = request.end() > 0 ? request.end() : start + RANGE_MAX_LINES - 1;
      end = Math.min(total, Math.min(Math.max(start, requestedEnd), start + RANGE_MAX_LINES - 1));
    }
    StringBuilder out = new StringBuilder();
    out.append(String.format(FILE_HEADER, path, start, end, total, origin));
    for (int i = start; i <= end; i++) {
      out.append('\n').append(i).append(' ').append(cutString(lines[i - 1], MAX_LINE_LENGTH));
    }
    if (head) {
      out.append("\n\n").append(String.format(FUNCTION_INDEX, total));
      definitions(lines, total).forEach(entry -> out.append('\n').append(entry));
    }
    return out.toString();
  }

  private static List<String> definitions(String[] lines, int total) {
    List<String> entries = new ArrayList<>();
    for (int i = 0; i < total && entries.size() < MAX_INDEX_ENTRIES; i++) {
      String line = cutString(lines[i], MAX_INDEX_ENTRY_LENGTH);
      if (!lines[i].stripTrailing().endsWith(";") && DEFINITION.matcher(line).matches()) {
        entries.add((i + 1) + ": " + line);
      }
    }
    return entries;
  }

  /** The paths whose whole content a get_content result with {@code files} shows. */
  static List<String> wholeFilePaths(String output) {
    return output == null
        ? List.of()
        : WHOLE_FILE_HEADER.matcher(output).results().map(match -> match.group(1)).toList();
  }

  /**
   * Whether the reviewed patch already has this file with its whole content
   * (patchFullFileMaxBytes).
   */
  private boolean isShownInFullInPatch(
      ResolvedPath resolvedPath, GitRepoFiles.ToolFileContent file) {
    if (config == null
        || config.getPatchFullFileMaxBytes() <= 0
        || resolvedPath.change() != change
        || file.binary()
        || file.sizeBytes() > config.getPatchFullFileMaxBytes()) {
      return false;
    }
    Set<String> changed = changedFiles(change);
    return changed != null
        && changed.contains(resolvedPath.path())
        && FileUtils.isFileExtensionEnabled(
            resolvedPath.path(),
            config.getEnabledFileExtensions(),
            config.getDisabledFileExtensions());
  }

  /**
   * Maps upstream's per-call grep {@code scope} ("change" or "project") onto the search scope; any
   * other value, or none, keeps the operator's {@code codeContextSearchScope}.
   */
  private CodeContextSearchScope grepScope(String scope) {
    if ("project".equalsIgnoreCase(scope)) {
      return CodeContextSearchScope.REPOSITORY;
    }
    if ("change".equalsIgnoreCase(scope)) {
      return CodeContextSearchScope.CHANGED_FILES;
    }
    return searchScope;
  }

  private String grep(String string, String path, CodeContextSearchScope scope) throws IOException {
    if (string == null || string.isEmpty()) {
      return CONTEXT_NOT_PROVIDED;
    }
    Optional<ContextPath> contextPath = resolveContextPath(path);
    List<String> matches = new ArrayList<>();
    if (contextPath.isPresent()) {
      CodeContextProject project = contextPath.get().project();
      gitRepoFiles
          .grepRepository(project.project(), project.commitId(), contextPath.get().path(), string)
          .forEach(match -> matches.add(project.prefix() + match));
    } else if (scope == CodeContextSearchScope.REPOSITORY) {
      return grepRepository(string, path);
    } else {
      matches.addAll(grep(resolve(null), string));
      for (Map.Entry<String, GerritChange> member : reviewGroupChangesByPrefix.entrySet()) {
        if (member.getValue() != change) {
          matches.addAll(grep(new ResolvedPath(member.getValue(), member.getKey(), ""), string));
        }
      }
      String pathFilter = path == null ? "" : path.replaceAll("^/+", "");
      if (!pathFilter.isEmpty()) {
        matches.removeIf(match -> !match.startsWith(pathFilter));
      }
    }
    if (matches.isEmpty()) {
      return contextPath.isPresent() ? CONTEXT_NOT_PROVIDED : NOT_FOUND_IN_CHANGED_FILES;
    }
    return String.join("\n", matches);
  }

  /** Searches for several strings; each gets its own section in the result. */
  private String grep(List<String> strings, String path, int context, CodeContextSearchScope scope)
      throws IOException {
    if (strings.isEmpty()) {
      return CONTEXT_NOT_PROVIDED;
    }
    List<String> sections = new ArrayList<>();
    if (scope == CodeContextSearchScope.REPOSITORY && resolveContextPath(path).isEmpty()) {
      grepRepository(strings, path, context)
          .forEach((string, result) -> sections.add("## " + string + "\n" + result));
    } else {
      for (String string : strings) {
        sections.add("## " + string + "\n" + grep(string, path, scope));
      }
    }
    return String.join("\n\n", sections);
  }

  private String grepRepository(String string, String path) throws IOException {
    return grepRepository(List.of(string), path, 0).get(string);
  }

  private Map<String, String> grepRepository(List<String> strings, String path, int context)
      throws IOException {
    List<ResolvedPath> targets = new ArrayList<>();
    if (path != null && !path.isBlank()) {
      targets.add(resolve(path));
    } else {
      targets.add(resolve(null));
      for (Map.Entry<String, GerritChange> member : reviewGroupChangesByPrefix.entrySet()) {
        if (member.getValue() != change) {
          targets.add(new ResolvedPath(member.getValue(), member.getKey(), ""));
        }
      }
    }
    List<Map<String, GitRepoFiles.BoundedGrep>> results = new ArrayList<>();
    for (ResolvedPath target : targets) {
      results.add(
          gitRepoFiles.grepPatchSetRepository(
              config,
              target.change(),
              target.path() == null ? "" : target.path(),
              strings,
              context));
    }
    Map<String, String> outputs = new LinkedHashMap<>();
    for (String string : strings) {
      outputs.put(string, formatGrep(string, targets, results));
    }
    return outputs;
  }

  private static String formatGrep(
      String string,
      List<ResolvedPath> targets,
      List<Map<String, GitRepoFiles.BoundedGrep>> results) {
    List<String> lines = new ArrayList<>();
    int omitted = 0;
    boolean fileLimitReached = false;
    for (int i = 0; i < targets.size(); i++) {
      GitRepoFiles.BoundedGrep result = results.get(i).get(string);
      if (result == null) {
        continue;
      }
      String prefix = targets.get(i).prefix();
      int room = Math.max(0, GitRepoFiles.REPOSITORY_GREP_MAX_MATCHES - lines.size());
      List<String> matches = result.matches();
      matches.stream()
          .limit(room)
          .forEach(
              match ->
                  lines.add(
                      prefix + (prefix.isEmpty() ? match : match.replace("\n", "\n" + prefix))));
      omitted += result.omittedMatches() + Math.max(0, matches.size() - room);
      fileLimitReached |= result.fileLimitReached();
    }
    if (lines.isEmpty() && omitted == 0) {
      return fileLimitReached
          ? String.format(REPOSITORY_GREP_FILE_LIMIT, GitRepoFiles.CONTEXT_MAX_GREP_FILES)
          : NO_MATCH_IN_REPOSITORY;
    }
    if (omitted > 0) {
      lines.add(
          String.format(
              REPOSITORY_GREP_OMITTED,
              omitted,
              GitRepoFiles.REPOSITORY_GREP_MAX_MATCHES,
              GitRepoFiles.REPOSITORY_GREP_MAX_MATCHES_PER_FILE));
    }
    if (fileLimitReached) {
      lines.add(String.format(REPOSITORY_GREP_FILE_LIMIT, GitRepoFiles.CONTEXT_MAX_GREP_FILES));
    }
    return String.join("\n", lines);
  }

  private List<String> grep(ResolvedPath resolvedPath, String string) {
    Set<String> changed = changedFiles(resolvedPath.change());
    List<String> matches =
        gitRepoFiles.grepPatchSet(config, resolvedPath.change(), string, changed);
    if (matches == null) {
      return List.of();
    }
    return matches.stream().map(match -> resolvedPath.prefix() + match).toList();
  }

  /**
   * Resolves a tool path to the review group member it refers to. Unprefixed paths refer to the
   * change under review; in a merged review group they are reported back with its prefix.
   */
  private ResolvedPath resolve(String path) {
    String normalizedPath = path == null ? "" : path.replaceAll("^/+", "");
    String ownPrefix = "";
    for (Map.Entry<String, GerritChange> member : reviewGroupChangesByPrefix.entrySet()) {
      String prefix = member.getKey();
      if (normalizedPath.startsWith(prefix)
          || normalizedPath.equals(prefix.substring(0, prefix.length() - 1))) {
        return new ResolvedPath(
            member.getValue(),
            prefix,
            normalizedPath.length() > prefix.length()
                ? normalizedPath.substring(prefix.length())
                : "");
      }
      if (member.getValue() == change) {
        ownPrefix = prefix;
      }
    }
    return new ResolvedPath(change, ownPrefix, path);
  }

  private record ResolvedPath(GerritChange change, String prefix, String path) {}

  /** Resolves a tool path that starts with {@code reviewai-context/<project>/}. */
  private Optional<ContextPath> resolveContextPath(String path) {
    if (path == null || codeContextProjects.isEmpty()) {
      return Optional.empty();
    }
    String normalizedPath = path.replaceAll("^/+", "");
    return codeContextProjects.stream()
        .filter(
            project ->
                normalizedPath.startsWith(project.prefix())
                    || normalizedPath.equals(
                        project.prefix().substring(0, project.prefix().length() - 1)))
        // Prefer the longest prefix when a project name is a path prefix of another one.
        .max(Comparator.comparingInt(project -> project.prefix().length()))
        .map(
            project ->
                new ContextPath(
                    project,
                    normalizedPath.length() > project.prefix().length()
                        ? normalizedPath.substring(project.prefix().length())
                        : ""));
  }

  private record ContextPath(CodeContextProject project, String path) {}

  /** Whether a get_content result holds the whole file (not a note, a binary or a truncation). */
  static boolean isWholeFileContent(String output) {
    if (output == null || output.isBlank() || output.equals(CONTEXT_NOT_PROVIDED)) {
      return false;
    }
    String shownInFullPrefix = SHOWN_IN_FULL.substring(0, SHOWN_IN_FULL.indexOf("%s"));
    String binaryPrefix = BINARY_FILE.substring(0, BINARY_FILE.indexOf('('));
    String truncatedMarker = TRUNCATED_FILE.substring(0, TRUNCATED_FILE.indexOf(':')).strip();
    return !output.startsWith(shownInFullPrefix)
        && !output.startsWith(binaryPrefix)
        && !output.contains(truncatedMarker);
  }

  static JsonObject parseArguments(String arguments) {
    if (arguments == null || arguments.isBlank()) {
      return new JsonObject();
    }
    return JsonParser.parseString(arguments).getAsJsonObject();
  }

  private String getChangeId() {
    return change == null ? "<unknown-change>" : change.getFullChangeId();
  }
}
