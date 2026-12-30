"""Run with Python 3.10+ and Git on Windows, Linux or macOS; no third-party packages."""
from __future__ import annotations

import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest
import uuid

TOOL = Path(__file__).resolve().parents[1] / "agent_docs.py"


class AgentDocsTests(unittest.TestCase):
    def setUp(self):
        self.fixture = tempfile.TemporaryDirectory(prefix="yanamix docs-é-")
        self.base = Path(self.fixture.name)
        self.repo = self.base / "repo 中文"
        self.repo.mkdir()
        self.git("init", "--quiet")
        self.commit("fixture", empty=True)
        self.docs = self.repo / "docs"
        self.docs.mkdir()
        self.sessions = self.repo / ".git/agent-state/sessions"

    def tearDown(self):
        # Recursive cleanup is restricted to this test's own system temporary directory.
        owned = self.base.resolve()
        self.assertEqual(owned.parent, Path(tempfile.gettempdir()).resolve())
        self.assertTrue(owned.name.startswith("yanamix docs-é-"))
        self.fixture.cleanup()

    def git(self, *args, root=None):
        process = subprocess.run(
            ["git", "--no-optional-locks", "-C", str(root or self.repo), *args],
            capture_output=True, encoding="utf-8", check=True,
        )
        return process.stdout.rstrip("\r\n")

    def commit(self, message, empty=False):
        args = ["-c", "user.name=AgentDocsTest", "-c", "user.email=agent-docs@example.invalid",
                "-c", "commit.gpgsign=false", "-c", "core.hooksPath=disabled-hooks",
                "commit", "--quiet", "--no-verify", "-m", message]
        if empty:
            args.append("--allow-empty")
        self.git(*args)

    def write(self, relative, text, root=None, encoding="utf-8"):
        path = (root or self.repo) / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding=encoding)
        return path

    def document(self, relative="docs/guide.md", *, kind="guide", status="accepted", scope=None,
                 body="", root=None, **extra):
        metadata = {"kind": kind, "status": status, "scope": scope if scope is not None else ["test/guide"], **extra}
        return self.write(relative, "# 文档\n\n<!-- agent-docs " + json.dumps(metadata, ensure_ascii=False) + " -->\n" + body, root=root)

    def session(self, *, root=None, **changes):
        session_id = str(uuid.uuid4())
        data = dict(schema_version=1, session_id=session_id, worktree_path=str(root or self.repo),
                    branch="fixture", head=self.git("rev-parse", "HEAD"), scope_paths=["docs/shared.md"],
                    scope_topics=["test/shared"], activity="working", updated_at="2000-01-01T00:00:00Z",
                    next_action="继续核对", evidence=[])
        data.update(changes)
        self.sessions.mkdir(parents=True, exist_ok=True)
        path = self.sessions / (session_id + ".json")
        path.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
        return path, data

    def invoke(self, command="check", *, root=None, json_output=True, default_root=False, env=None):
        args = [sys.executable, str(TOOL)]
        if command is not None:
            args.append(command)
        if not default_root:
            args += ["--root", str(root or self.repo)]
        if json_output:
            args.append("--json")
        process = subprocess.run(args, cwd=self.repo, capture_output=True, env=env)
        text = process.stdout.decode("utf-8")
        if not json_output:
            return process.returncode, text
        try:
            result = json.loads(text)
        except (ValueError, UnicodeError) as error:
            self.fail(f"CLI did not return UTF-8 JSON: exit={process.returncode}; stdout={text!r}; stderr={process.stderr.decode('utf-8', errors='replace')}; {error}")
        return process.returncode, result

    def diagnostics(self, result, code):
        return [item for item in result["diagnostics"] if item["code"] == code]

    def test_history_index_requires_real_owners_and_archive_entries(self):
        self.document(archived_sources=["docs/work/old/record.md"])
        self.write("docs/history/paths.json", json.dumps({"schema_version": 1, "entries": [
            {"source_path": "old.md", "public_path": None, "current_owners": ["docs/missing.md"]}
        ]}))
        code, result = self.invoke()
        self.assertEqual(code, 1)
        self.assertTrue(self.diagnostics(result, "missing-archive-entry"))
        self.assertTrue(self.diagnostics(result, "missing-history-target"))
        self.write("docs/missing.md", "Guide")
        self.write("docs/history/archive.md", "### source-" + "a" * 40 +
                   "\n\nTitle\n\n- `docs/work/old/record.md`\n- SHA-256 `" + "1" * 64 + "`\n")
        self.write("docs/.private-archives/secret.md", "<!-- agent-docs invalid -->")
        code, result = self.invoke()
        self.assertEqual(code, 0, result["diagnostics"])
        self.assertTrue(self.diagnostics(result, "archive-index-only"))
        self.document(sources=["docs/work/old/record.md"])
        code, result = self.invoke()
        self.assertEqual(code, 1)
        self.assertTrue(self.diagnostics(result, "missing-reference"))

    def test_inspect_identity_and_default_command(self):
        code, result = self.invoke(None, default_root=True)
        self.assertEqual(code, 0)
        self.assertEqual(result["command"], "Inspect")
        # The Windows runner may use an 8.3 TEMP alias while Git returns the long path.
        reported_root = Path(result["repository"]["root"])
        self.assertTrue(reported_root.is_absolute(), reported_root)
        self.assertTrue(reported_root.samefile(self.repo), (reported_root, self.repo))
        self.assertEqual(result["repository"]["head"], self.git("rev-parse", "HEAD"))
        self.assertEqual(result["documents"], [])

    def test_missing_and_empty_session_store_are_explicit(self):
        for create in (False, True):
            if create:
                self.sessions.mkdir(parents=True)
            code, result = self.invoke("inspect")
            self.assertEqual(code, 0)
            self.assertEqual(len(self.diagnostics(result, "no-session-records")), 1)
            self.assertEqual(result["sessions"], [])

    def test_malformed_session_json(self):
        self.write(".git/agent-state/sessions/broken.json", "{bad json")
        code, result = self.invoke("inspect")
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "invalid-session-json")), 1)

    def test_unsupported_session_version(self):
        self.write(".git/agent-state/sessions/version.json", '{"schema_version":2}')
        code, result = self.invoke("inspect")
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "unsupported-session-version")), 1)

    def test_incomplete_or_nonobject_session(self):
        for text in ('{"schema_version":1}', '[]'):
            self.write(".git/agent-state/sessions/incomplete.json", text)
            code, result = self.invoke("inspect")
            self.assertEqual(code, 1)
            self.assertEqual(len(self.diagnostics(result, "invalid-session-schema")), 1)

    def test_invalid_session_scope_and_timestamp(self):
        path, data = self.session(scope_paths=42)
        for changes in ({"scope_paths": 42}, {"scope_paths": [], "updated_at": "2000-01-01T00:00:00"}):
            data.update(changes)
            path.write_text(json.dumps(data), encoding="utf-8")
            code, result = self.invoke("inspect")
            self.assertEqual(code, 1)
            self.assertEqual(len(self.diagnostics(result, "invalid-session-schema")), 1)

    def test_old_timezone_timestamp_and_bom_are_preserved(self):
        path, data = self.session(updated_at="2000-01-01T08:00:00+08:00")
        path.write_text(json.dumps(data), encoding="utf-8-sig")
        code, result = self.invoke("inspect")
        self.assertEqual(code, 0)
        self.assertEqual(result["sessions"][0]["updated_at"], data["updated_at"])
        self.assertEqual(result["sessions"][0]["activity"], "working")

    def test_unavailable_worktree_is_reported_without_expiring_session(self):
        self.session(worktree_path=str(self.base / "missing"))
        code, result = self.invoke("inspect")
        self.assertEqual(code, 0)
        self.assertEqual(len(result["sessions"]), 1)
        self.assertEqual(len(self.diagnostics(result, "missing-session-worktree")), 1)

    def test_powershell_fractional_timestamp_precision_is_not_rejected_or_changed(self):
        path, data = self.session()
        for timestamp in ("2026-10-03T10:49:06.9718936+08:00",
                          "2026-10-03T02:49:06.97189361234567890123456789Z"):
            data["updated_at"] = timestamp
            path.write_text(json.dumps(data), encoding="utf-8")
            code, result = self.invoke("inspect")
            self.assertEqual(code, 0)
            self.assertEqual(result["sessions"][0]["updated_at"], timestamp)

    def test_invalid_calendar_timestamp_is_explicit(self):
        self.session(updated_at="2026-02-30T10:49:06.9718936+08:00")
        code, result = self.invoke("inspect")
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "invalid-session-schema")), 1)

    def test_shared_worktree_common_directory(self):
        other = self.base / "other tree 中文"
        self.git("worktree", "add", "--quiet", "-b", "parallel", str(other))
        self.session()
        self.session(root=other)
        first_code, first = self.invoke("inspect")
        other_code, second = self.invoke("inspect", root=other)
        self.assertEqual((first_code, other_code), (0, 0))
        self.assertEqual(first["repository"]["common_dir"], second["repository"]["common_dir"])
        self.assertEqual(len(second["sessions"]), 2)
        self.assertEqual(len(self.diagnostics(second, "scope-overlap")), 1)

    def test_finished_session_retains_history_without_active_overlap(self):
        self.session()
        self.session(activity="finished")
        code, result = self.invoke("inspect")
        self.assertEqual(code, 0)
        self.assertEqual(len(result["sessions"]), 2)
        self.assertEqual(self.diagnostics(result, "scope-overlap"), [])

    def test_scope_parent_and_backslash_overlap(self):
        self.session(scope_paths=["docs\\topic"], scope_topics=[])
        self.session(scope_paths=["docs/topic/child.md"], scope_topics=[])
        code, result = self.invoke("inspect")
        self.assertEqual(code, 0)
        self.assertEqual(len(self.diagnostics(result, "scope-overlap")), 1)

    def test_adjacent_path_prefix_does_not_overlap(self):
        self.session(scope_paths=["docs/topic"], scope_topics=[])
        self.session(scope_paths=["docs/topic-extra/file.md"], scope_topics=[])
        _, result = self.invoke("inspect")
        self.assertEqual(self.diagnostics(result, "scope-overlap"), [])

    def test_scope_case_follows_host_path_rules(self):
        self.session(scope_paths=["docs/Topic.md"], scope_topics=[])
        self.session(scope_paths=["docs/topic.md"], scope_topics=[])
        _, result = self.invoke("inspect")
        self.assertEqual(len(self.diagnostics(result, "scope-overlap")), 1 if os.name == "nt" else 0)

    def test_managed_document_is_discovered(self):
        self.document()
        code, result = self.invoke()
        self.assertEqual(code, 0)
        self.assertEqual([d["path"] for d in result["documents"]], ["docs/guide.md"])
        self.assertTrue(result["documents"][0]["managed"])

    def test_missing_required_inline_link(self):
        self.document(body="[source](missing.md)\n")
        code, result = self.invoke()
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "missing-link")), 1)

    def test_malformed_metadata_cannot_be_reclassified_as_legacy(self):
        self.write("docs/bad.md", "# Broken\n<!-- agent-docs not-json -->")
        code, result = self.invoke()
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "invalid-document-metadata")), 1)
        self.assertEqual(result["documents"], [])

    def test_invalid_document_schema_and_reference_types(self):
        for metadata in ({"kind": "decision", "status": "accepted", "scope": []},
                         {"kind": "guide", "status": "accepted", "scope": ["test"], "sources": 42}):
            self.write("docs/bad.md", "<!-- agent-docs " + json.dumps(metadata) + " -->")
            code, result = self.invoke()
            self.assertEqual(code, 1)
            self.assertEqual(len(self.diagnostics(result, "invalid-document-schema")), 1)

    def test_duplicate_uuid_includes_all_paths(self):
        identity = str(uuid.uuid4())
        self.document("docs/a.md", kind="decision", id=identity)
        self.document("docs/b.md", kind="decision", id=identity.upper())
        code, result = self.invoke()
        self.assertEqual(code, 1)
        diagnostic = self.diagnostics(result, "duplicate-id")[0]
        self.assertIn("docs/a.md", diagnostic["path"])
        self.assertIn("docs/b.md", diagnostic["path"])

    def test_supersedes_cycle_is_explicit(self):
        self.document("docs/a.md", kind="decision", id=str(uuid.uuid4()), supersedes=["docs/b.md"])
        self.document("docs/b.md", kind="decision", id=str(uuid.uuid4()), supersedes=["docs/a.md"])
        code, result = self.invoke()
        self.assertEqual(code, 1)
        self.assertTrue(self.diagnostics(result, "supersedes-cycle"))

    def test_long_replacement_chain_has_no_recursion_limit(self):
        # More decisions than Python's default call-stack depth; this is test data, not a runtime cap.
        for i in range(1100):
            self.document(f"docs/chain/{i:04}.md", kind="decision", id=str(uuid.uuid4()),
                          supersedes=[f"docs/chain/{i+1:04}.md"] if i < 1099 else [])
        code, result = self.invoke()
        self.assertEqual(code, 0)
        self.assertEqual(len(result["documents"]), 1100)

    def test_legacy_number_collisions_in_list(self):
        self.write("docs/adr/0026-first.md", "# One")
        self.write("docs/adr/0026-second.md", "# Two")
        code, result = self.invoke("list")
        self.assertEqual(code, 0)
        self.assertEqual(len(result["documents"]), 2)
        self.assertEqual(len(self.diagnostics(result, "legacy-number-collision")), 1)

    def test_archive_number_namespaces_remain_distinct(self):
        for relative in ("docs/history/legacy/adr/0026-first.md", "docs/history/legacy/adr/0026-second.md",
                         "docs/history/legacy/adr/0001-main.md", "docs/history/legacy/mediamp-mpv/adr-0001-local.md"):
            self.write(relative, "# Historical")
        code, result = self.invoke("list")
        self.assertEqual(code, 0)
        collisions = self.diagnostics(result, "legacy-number-collision")
        self.assertEqual(len(collisions), 1)
        self.assertIn("docs/history/legacy/adr/0026-first.md", collisions[0]["path"])
        self.assertNotIn("adr-0001-local", collisions[0]["path"])

    def test_missing_legacy_link_is_visible_warning(self):
        self.write("docs/legacy.md", "# Legacy\n[old](gone.md)")
        code, result = self.invoke()
        self.assertEqual(code, 0)
        self.assertEqual(len(self.diagnostics(result, "legacy-missing-link")), 1)

    def test_required_historical_source_is_still_checked(self):
        self.document("docs/history/required.md", kind="historical", status="historical",
                      sources=["docs/history/missing.md"])
        code, result = self.invoke()
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "missing-reference")), 1)

    def test_optional_missing_source_is_explicit(self):
        self.document(optional_sources=["docs/external/sdk.md"], body="[SDK](external/sdk.md)")
        code, result = self.invoke()
        self.assertEqual(code, 0)
        self.assertEqual(len(self.diagnostics(result, "optional-source-unavailable")), 1)

    def test_optional_does_not_override_required_source(self):
        self.document(optional_sources=["docs/sdk.md"], sources=["docs/sdk.md"], body="[SDK](sdk.md)")
        code, result = self.invoke()
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "missing-reference")), 1)

    def test_fenced_and_inline_examples_are_not_live_contracts(self):
        self.document(body='```text\n<!-- agent-docs malformed -->\n[example](missing.md)\n```\nInline `[example](other.md)`.')
        code, result = self.invoke()
        self.assertEqual(code, 0)
        self.assertEqual(self.diagnostics(result, "missing-link"), [])

    def test_unicode_bom_space_and_encoded_filename_links(self):
        self.write("docs/目录/资料 #1.md", "# Evidence")
        # An encoded '#' is a filename character, not a URL fragment.
        self.document(body='[angle](<目录/资料 %231.md>)\n[encoded](目录/资料%20%231.md)', scope=["test/中文"])
        guide = self.repo / "docs/guide.md"
        guide.write_text(guide.read_text(encoding="utf-8"), encoding="utf-8-sig")
        code, result = self.invoke(env={**os.environ, "PYTHONIOENCODING": "ascii"})
        self.assertEqual(code, 0)
        guide_document = next(d for d in result["documents"] if d["path"] == "docs/guide.md")
        self.assertEqual(guide_document["metadata"]["scope"], ["test/中文"])

    def test_invalid_utf8_document_is_explicit_error(self):
        (self.docs / "bad.md").write_bytes(b"\xff\xfe\xff")
        code, result = self.invoke()
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "document-read-failed")), 1)

    def test_external_vendor_is_not_scanned(self):
        self.write("docs/external/vendor.md", "<!-- agent-docs not-project-metadata -->")
        self.document()
        code, result = self.invoke()
        self.assertEqual(code, 0)
        self.assertEqual([d["path"] for d in result["documents"]], ["docs/guide.md"])

    def test_sdk_exclusion_does_not_hide_public_index(self):
        self.write("docs/history/vendor/emby-sdk/vendor.md", "<!-- agent-docs not-project-metadata -->")
        self.document("docs/history/vendor/index.md", kind="historical", status="historical", body="[source](missing.md)")
        code, result = self.invoke()
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "missing-link")), 1)
        self.assertEqual([d["path"] for d in result["documents"]], ["docs/history/vendor/index.md"])

    def test_symlink_directory_is_not_traversed(self):
        outside = self.base / "outside"
        outside.mkdir()
        (outside / "bad.md").write_text("<!-- agent-docs malformed -->", encoding="utf-8")
        try:
            (self.docs / "linked").symlink_to(outside, target_is_directory=True)
        except OSError as error:
            if os.name == "nt" and error.winerror == 1314:
                self.skipTest("Windows account lacks symbolic-link privilege; Linux test must cover traversal.")
            raise
        code, result = self.invoke()
        self.assertEqual(code, 0)
        self.assertEqual(result["documents"], [])
        self.assertEqual(len(self.diagnostics(result, "linked-document-path")), 1)

    def test_clone_has_documents_without_shared_local_state(self):
        self.document()
        self.session()
        self.git("add", "docs")
        self.commit("documents")
        clone = self.base / "clone"
        self.git("clone", "--quiet", "--no-hardlinks", str(self.repo), str(clone))
        code, result = self.invoke(root=clone)
        self.assertEqual(code, 0)
        self.assertTrue(result["documents"])
        self.assertEqual(result["sessions"], [])
        self.assertEqual(len(self.diagnostics(result, "no-session-records")), 1)

    def test_invalid_repository_has_structured_failure(self):
        outside = self.base / "not a repo"
        outside.mkdir()
        code, result = self.invoke("inspect", root=outside)
        self.assertEqual(code, 1)
        self.assertEqual(len(self.diagnostics(result, "inspection-failed")), 1)

    def test_inspect_and_check_do_not_modify_files_or_index(self):
        self.document()
        self.session()
        self.git("add", "docs")
        self.commit("documents")
        self.document(body="a dirty document\n")
        def fingerprint():
            return {str(p.relative_to(self.repo)): hashlib.sha256(p.read_bytes()).hexdigest()
                    for p in self.repo.rglob("*") if p.is_file()}
        before = fingerprint()
        for command in ("inspect", "check", "list"):
            code, _ = self.invoke(command)
            self.assertEqual(code, 0)
        self.assertEqual(before, fingerprint())

    def test_human_list_contains_paths(self):
        self.document()
        code, text = self.invoke("list", json_output=False)
        self.assertEqual(code, 0)
        self.assertIn("docs/guide.md", text)
        self.assertIn("accepted", text)

    def test_metadata_beyond_powershell_serialization_depth_is_complete(self):
        nested = None
        for _ in range(110):
            nested = {"next": nested}
        self.document(extra=nested)
        code, result = self.invoke()
        self.assertEqual(code, 0)
        observed = result["documents"][0]["metadata"]["extra"]
        for _ in range(110):
            observed = observed["next"]
        self.assertIsNone(observed)

    def test_native_serialization_failure_never_prints_partial_success(self):
        tool = runpy.run_path(str(TOOL))
        result = tool["new_result"]("Check")
        cycle = {}
        cycle["self"] = cycle
        result["documents"] = [cycle]
        result["ok"] = True
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = tool["emit_result"](result, True)
        reported = json.loads(output.getvalue())
        self.assertEqual(code, 1)
        self.assertFalse(reported["ok"])
        self.assertEqual(len(self.diagnostics(reported, "output-serialization-failed")), 1)

    def test_bad_command_reports_usage_error(self):
        process = subprocess.run([sys.executable, str(TOOL), "not-a-command"], capture_output=True)
        self.assertEqual(process.returncode, 2)
        self.assertIn(b"usage:", process.stderr)


if __name__ == "__main__":
    unittest.main(verbosity=2)
