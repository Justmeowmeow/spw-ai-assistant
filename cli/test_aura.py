"""Native CLI/MCP contracts against a temporary HTTP Bridge; never touches SPW or real music."""
import contextlib
import http.server
import json
import os
from pathlib import Path
import queue
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]
EXE = Path(os.environ.get('AURA_CLI', ROOT / 'cli/target/release' / ('aura.exe' if os.name == 'nt' else 'aura')))


class NativeContractTest(unittest.TestCase):
    def setUp(self):
        self.assertTrue(EXE.is_file(), 'Build native CLI first: cargo build --release --locked --manifest-path cli/Cargo.toml')
        workspace = ROOT / '.tmp/test-data/cli-native'
        workspace.mkdir(parents=True, exist_ok=True)
        self.root = Path(tempfile.mkdtemp(dir=workspace))
        self.requests = []
        self.reply = lambda path, body: (200, {'ok': True, 'message': '完成'})
        self.started = threading.Event()
        self.release = threading.Event()
        owner = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                self.handle_request()

            def do_POST(self):
                self.handle_request()

            def handle_request(self):
                body = self.rfile.read(int(self.headers.get('Content-Length', 0)))
                body = json.loads(body) if body else None
                owner.requests.append((self.command, self.path, body, self.headers.get('Authorization')))
                status, result = owner.reply(self.path, body)
                raw = result if isinstance(result, bytes) else json.dumps(result, ensure_ascii=False).encode()
                self.send_response(status)
                if self.path == '/v1/chat' and owner.delay_chat:
                    owner.started.set()
                    owner.release.wait(5)
                self.send_header('Content-Length', str(len(raw) + owner.extra_length))
                self.send_header('Connection', 'close')
                self.end_headers()
                try:
                    self.wfile.write(raw)
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    pass

            def log_message(self, *args):
                pass

        self.extra_length = 0
        self.delay_chat = False
        self.server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={'poll_interval': 0.01}, daemon=True)
        self.thread.start()
        self.config = self.root / 'bridge.json'
        self.config.write_text(json.dumps({'host': '127.0.0.1', 'port': self.server.server_port, 'token': 'fixture-token', 'running': True}), encoding='utf-8')
        self.env = dict(os.environ, AURA_BRIDGE_FILE=str(self.config), HTTP_PROXY='http://127.0.0.1:1', ALL_PROXY='http://127.0.0.1:1')

    def tearDown(self):
        self.release.set()
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(2)

    def cli(self, *args):
        return subprocess.run([str(EXE), *args], env=self.env, capture_output=True, encoding='utf-8', timeout=8)

    def pending(self, **updates):
        return {'ok': False, 'requires_confirmation': True,
                'pending_action': {'id': 'frozen-id', 'status': 'pending', 'title': '原预览', 'summary': '两首歌曲',
                                   'review_details': 'C:/Music/歌曲.flac → C:/Sorted/歌曲.flac', **updates}}

    @contextlib.contextmanager
    def mcp(self, version='2025-11-25'):
        process = subprocess.Popen([str(EXE), 'mcp'], env=self.env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                   stderr=subprocess.PIPE, encoding='utf-8', bufsize=1)
        output = queue.Queue()

        def read():
            for line in process.stdout:
                output.put(json.loads(line))

        reader = threading.Thread(target=read, daemon=True)
        reader.start()

        def send(method, params=None, request_id=None):
            message = {'jsonrpc': '2.0', 'method': method}
            if request_id is not None:
                message['id'] = request_id
            if params is not None:
                message['params'] = params
            process.stdin.write(json.dumps(message) + '\n')
            process.stdin.flush()

        def receive():
            return output.get(timeout=5)

        try:
            send('initialize', {'protocolVersion': version, 'capabilities': {}, 'clientInfo': {'name': 'fixture', 'version': '1'}}, 0)
            initialized = receive()
            send('notifications/initialized')
            yield process, send, receive, initialized
        finally:
            self.release.set()
            process.stdin.close()
            try:
                process.wait(timeout=8)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=3)
                raise
            reader.join(2)
            process.stdout.close()
            stderr = process.stderr.read()
            process.stderr.close()
            self.assertEqual(0, process.returncode, stderr)

    def test_status_bypasses_proxy_and_preserves_unicode(self):
        result = self.cli('status', '--json')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual('完成', json.loads(result.stdout)['message'])
        self.assertEqual('Bearer fixture-token', self.requests[0][3])

    def test_yes_confirms_original_id_without_reissuing_tool(self):
        self.reply = lambda path, body: (200, self.pending() if path == '/v1/tools/call' else {'ok': True})
        result = self.cli('--json', 'call', 'remove_library_tracks', '{"track_indices":[1,2]}', '--yes')
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertEqual(['/v1/tools/call', '/v1/actions/confirm'], [r[1] for r in self.requests])
        self.assertEqual({'action_id': 'frozen-id'}, self.requests[1][2])

    def test_missing_id_never_retries_or_uses_legacy_confirmation(self):
        self.reply = lambda path, body: (200, {'requires_confirmation': True})
        result = self.cli('--json', 'call', 'fixture', '{}', '--yes')
        self.assertEqual(2, result.returncode)
        self.assertEqual(1, len(self.requests))

    def test_confirm_and_cancel_forward_only_id(self):
        for command in ('confirm', 'cancel'):
            result = self.cli(command, 'frozen-id', '--json')
            self.assertEqual(0, result.returncode)
            self.assertEqual({'action_id': 'frozen-id'}, self.requests[-1][2])

    def test_invalid_arguments_never_reach_bridge(self):
        for args in ('[]', 'null', '{bad'):
            result = self.cli('--json', 'call', 'fixture', args)
            self.assertEqual(2, result.returncode)
        self.assertEqual([], self.requests)

    def test_discovery_rejects_remote_host_stopped_port_and_header_injection(self):
        for update in ({'host': 'example.com'}, {'running': False}, {'port': 65536}, {'port': True}, {'token': 'secret\r\nInjected: yes'}):
            config = {'host': '127.0.0.1', 'port': self.server.server_port, 'running': True, 'token': 'fixture-token'}
            config.update(update)
            self.config.write_text(json.dumps(config), encoding='utf-8')
            result = self.cli('--json', 'status')
            self.assertEqual(2, result.returncode)
            self.assertNotIn('secret', result.stdout + result.stderr)
        self.assertEqual([], self.requests)

    def test_malformed_discovery_does_not_echo_contents(self):
        self.config.write_text('{"token":"private-value",bad', encoding='utf-8')
        result = self.cli('--json', 'status')
        self.assertEqual(2, result.returncode)
        self.assertNotIn('private-value', result.stdout + result.stderr)

    def test_http_error_is_returned_as_error_data(self):
        self.reply = lambda path, body: (401, {'error': 'fixture unauthorized'})
        data = json.loads(self.cli('--json', 'status').stdout)
        self.assertEqual(401, data['http_status'])
        self.assertFalse(data['ok'])

    def test_redirect_is_not_followed(self):
        self.reply = lambda path, body: (302, {'location': 'http://example.com'})
        result = self.cli('--json', 'status')
        self.assertEqual(2, result.returncode)
        self.assertEqual(1, len(self.requests))

    def test_truncated_response_reports_unknown_without_retry(self):
        self.extra_length = 20
        result = self.cli('--json', 'status')
        self.assertEqual(2, result.returncode)
        self.assertIn('待核实', result.stdout)
        self.assertEqual(1, len(self.requests))

    def test_response_size_limit_is_checked_before_reading_the_body(self):
        self.extra_length = 33 * 1024 * 1024
        result = self.cli('--json', 'status')
        self.assertEqual(2, result.returncode)
        self.assertIn('32 MiB', result.stdout)

    def test_legacy_python_entry_only_forwards_to_native_client(self):
        executable = self.root / EXE.name
        shutil.copyfile(EXE, executable)
        if os.name != 'nt':
            executable.chmod(0o755)
        launcher = self.root / 'aura.py'
        shutil.copyfile(ROOT / 'cli/aura.py', launcher)
        result = subprocess.run([sys.executable, '-B', str(launcher), '--json', 'search', '夜晚'],
                                env=self.env, capture_output=True, encoding='utf-8', timeout=8)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual('夜晚', self.requests[0][2]['arguments']['query'])

    def test_plain_preview_includes_paths_changes_and_exact_confirmation(self):
        self.reply = lambda path, body: (200, self.pending(metadata_preview=[{'index': 1, 'changes': [{'old': 'Blues', 'new': 'Jazz'}]}]))
        result = self.cli('call', 'fixture')
        for text in ('C:/Music/歌曲.flac', 'Blues', 'Jazz', 'aura confirm frozen-id'):
            self.assertIn(text, result.stdout)
        self.assertEqual(0, result.returncode)

    def test_cli_shortcuts_keep_existing_tool_contracts(self):
        cases = [(['prev'], 'control_playback', {'action': 'previous'}),
                 (['seek', '1.25'], 'control_playback', {'action': 'seek', 'position_ms': 1250}),
                 (['search', '夜晚', '--favorites', '--limit', '3'], 'search_tracks', {'query': '夜晚', 'favorites_only': True, 'limit': 3}),
                 (['folder-tracks', 'C:/Music', '--no-recursive'], 'get_tracks_in_folder', {'folder_path': 'C:/Music', 'recursive': False, 'limit': 80}),
                 (['scan', '--reread', 'C:/Music'], 'scan_library', {'mode': 'paths', 'reread_existing': True, 'paths': ['C:/Music']})]
        for command, name, args in cases:
            result = self.cli(*command, '--json')
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual({'name': name, 'arguments': args}, self.requests[-1][2])

    def test_install_skill_writes_only_explicit_temporary_target(self):
        skill = b'---\nname: aura-spw\n---\nfixture'
        self.reply = lambda path, body: (200, skill)
        target = self.root / 'custom/skills/SKILL.md'
        result = self.cli('install-skill', '--target', str(target), '--json')
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertEqual(skill, target.read_bytes())

    def test_custom_skill_target_expands_home_without_writing_a_literal_tilde_directory(self):
        self.env['USERPROFILE' if os.name == 'nt' else 'HOME'] = str(self.root)
        skill = b'---\nname: aura-spw\n---\nfixture'
        self.reply = lambda path, body: (200, skill)
        result = self.cli('install-skill', '--target', '~/custom/SKILL.md', '--json')
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertEqual(skill, (self.root / 'custom/SKILL.md').read_bytes())

    def test_mcp_negotiates_only_supported_versions(self):
        for version in ('2024-11-05', '2099-01-01'):
            with self.mcp(version) as (_, send, receive, initialized):
                self.assertEqual(version if version == '2024-11-05' else '2025-11-25', initialized['result']['protocolVersion'])
                send('ping', request_id=1)
                self.assertEqual({}, receive()['result'])

    def test_mcp_schema_is_dynamic_with_generic_confirmation(self):
        schema = {'type': 'object', 'properties': {'field': {'type': 'string', 'enum': ['Jazz', 'Blues']}}}
        self.reply = lambda path, body: (200, {'ok': True, 'tools': [{'function': {'name': 'fixture', 'parameters': schema}}]})
        with self.mcp() as (_, send, receive, _):
            send('tools/list', request_id=1)
            tools = {t['name']: t for t in receive()['result']['tools']}
            self.assertEqual(schema, tools['fixture']['inputSchema'])
            self.assertIn('aura_confirm_action', tools)
            self.assertIn('aura_cancel_action', tools)

    def test_mcp_pending_keeps_review_id_and_image_without_boolean_authorization(self):
        self.reply = lambda path, body: (200, self.pending(cover_preview_base64='fixture-base64'))
        with self.mcp() as (_, send, receive, _):
            send('tools/call', {'name': 'fixture', 'arguments': {'confirm': True}}, 1)
            result = receive()['result']
            self.assertFalse(result['isError'])
            data = json.loads(result['content'][0]['text'])
            self.assertEqual('frozen-id', data['pending_action']['id'])
            self.assertNotIn('cover_preview_base64', data['pending_action'])
            self.assertEqual('image', result['content'][1]['type'])
            self.assertEqual({}, self.requests[0][2]['arguments'])

    def test_mcp_cancellation_keeps_ping_responsive_and_does_not_undo_or_confirm(self):
        self.delay_chat = True
        with self.mcp() as (_, send, receive, _):
            send('tools/call', {'name': 'aura_chat', 'arguments': {'prompt': 'fixture'}}, 'chat')
            self.assertTrue(self.started.wait(3))
            send('ping', request_id='ping')
            self.assertEqual('ping', receive()['id'])
            send('notifications/cancelled', {'requestId': 'chat'})
            result = receive()
            self.assertEqual('chat', result['id'])
            self.assertTrue(result['result']['isError'])
            self.assertIn('核实', result['result']['content'][0]['text'])
        self.assertEqual(['/v1/chat'], [r[1] for r in self.requests])

    def test_wrong_cancellation_id_does_not_cancel_active_request(self):
        self.delay_chat = True
        with self.mcp() as (_, send, receive, _):
            send('tools/call', {'name': 'aura_chat', 'arguments': {'prompt': 'fixture'}}, 1)
            self.assertTrue(self.started.wait(3))
            send('notifications/cancelled', {'requestId': 999})
            self.release.set()
            self.assertFalse(receive()['result']['isError'])

    def test_mcp_allows_parallel_queries_while_chat_is_waiting(self):
        self.delay_chat = True
        with self.mcp() as (_, send, receive, _):
            send('tools/call', {'name': 'aura_chat', 'arguments': {'prompt': 'fixture'}}, 1)
            self.assertTrue(self.started.wait(3))
            send('tools/call', {'name': 'fixture'}, 2)
            result = receive()
            self.assertEqual(2, result['id'])
            self.assertFalse(result['result']['isError'])
            self.release.set()
            self.assertEqual(1, receive()['id'])

    def test_mcp_bounds_concurrency_and_rejects_duplicate_active_ids(self):
        self.delay_chat = True
        with self.mcp() as (_, send, receive, _):
            for request_id in range(1, 5):
                send('tools/call', {'name': 'aura_chat', 'arguments': {'prompt': 'fixture'}}, request_id)
            deadline = time.monotonic() + 3
            while len(self.requests) < 4 and time.monotonic() < deadline:
                time.sleep(0.01)
            self.assertEqual(4, len(self.requests))
            send('tools/call', {'name': 'fixture'}, 5)
            self.assertEqual(-32000, receive()['error']['code'])
            send('tools/call', {'name': 'fixture'}, 1)
            self.assertEqual(-32600, receive()['error']['code'])
            self.release.set()
            self.assertEqual({1, 2, 3, 4}, {receive()['id'] for _ in range(4)})
        self.assertEqual(4, len(self.requests))

    def test_mcp_eof_stops_waiting_on_inflight_request(self):
        self.delay_chat = True
        with self.mcp() as (process, send, receive, _):
            send('tools/call', {'name': 'aura_chat', 'arguments': {'prompt': 'fixture'}}, 1)
            self.assertTrue(self.started.wait(3))
            process.stdin.close()
            process.wait(timeout=4)

    def test_mcp_parse_and_method_errors_are_json_rpc(self):
        with self.mcp() as (process, send, receive, _):
            process.stdin.write('{bad\n')
            process.stdin.flush()
            self.assertEqual(-32700, receive()['error']['code'])
            send('unknown', request_id=2)
            self.assertEqual(-32601, receive()['error']['code'])
            send('tools/list', [], 3)
            self.assertEqual(-32602, receive()['error']['code'])

    def test_mcp_reloads_discovery_between_requests(self):
        with self.mcp() as (_, send, receive, _):
            send('tools/call', {'name': 'fixture'}, 1)
            self.assertFalse(receive()['result']['isError'])
            self.config.write_text(json.dumps({'host': '127.0.0.1', 'port': 0, 'token': '', 'running': False}), encoding='utf-8')
            send('tools/call', {'name': 'fixture'}, 2)
            self.assertTrue(receive()['result']['isError'])
        self.assertEqual(1, len(self.requests))


if __name__ == '__main__':
    unittest.main()
