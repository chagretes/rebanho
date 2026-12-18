import json

from herdr_voice import transcript as tr

PROMPT = "🎙 tá funcionando?\n\n[modo voz: responda em português. ...]"
OTHER = "🎙 e a outra coisa?\n\n[modo voz: responda em português. ...]"
KEY = tr.prompt_key(PROMPT)


def _line(entry: dict) -> bytes:
    return json.dumps(entry, ensure_ascii=False).encode()


def _user(content, **extra) -> bytes:
    return _line({"type": "user", "message": {"content": content}, **extra})


def _queued(prompt: str) -> bytes:
    return _line({"type": "attachment", "attachment": {"type": "queued_command", "prompt": prompt}})


def _say(*blocks: dict, stop: str = "tool_use", mid: str = "m") -> bytes:
    return _line({"type": "assistant", "message": {"id": mid, "content": list(blocks), "stop_reason": stop}})


def _text(t: str) -> dict:
    return {"type": "text", "text": t}


TOOL = {"type": "tool_use", "name": "Bash"}


def test_a_long_agent_turn_speaks_the_final_reply():
    lines = [
        _user(PROMPT),
        _say(_text("checking the screenshots"), mid="a"),
        _say({"type": "tool_use", "name": "SendMessage", "input": {"summary": "Full duplex always listening"}}, mid="b"),
        _user([{"type": "tool_result", "content": "Full duplex always listening sent"}]),
        _say(TOOL, mid="c"),
        _user([{"type": "tool_result", "content": "ok"}]),
        _say(_text("Tá funcionando, sim.\n---\nDetalhes em português."), stop="end_turn", mid="d"),
    ]
    w = tr.turn_window(lines, KEY)
    assert w.state == tr.ENDED
    assert tr.pick_reply(w.texts) == "Tá funcionando, sim.\n---\nDetalhes em português."
    assert "Full duplex" not in " ".join(w.texts)


def test_turns_started_after_ours_by_other_sessions_are_not_ours():
    lines = [
        _user(PROMPT),
        _say(_text("Sim, funcionando."), stop="end_turn", mid="a"),
        _user("<cross-session-message>do X</cross-session-message>", isMeta=True),
        _say(_text("Doing X for the other session.\n---\nnot ours"), stop="end_turn", mid="b"),
    ]
    w = tr.turn_window(lines, KEY)
    assert w.state == tr.ENDED and w.texts == ["Sim, funcionando."]


def test_a_thinking_only_end_turn_does_not_end_it_before_the_text():
    lines = [_user(PROMPT), _say({"type": "thinking"}, stop="end_turn", mid="a")]
    assert tr.turn_window(lines, KEY).state == tr.OPEN
    lines.append(_say(_text("Pronto."), stop="end_turn", mid="a"))
    assert tr.turn_window(lines, KEY).texts == ["Pronto."]


def test_turn_duration_ends_the_window():
    lines = [_user(PROMPT), _say(_text("Feito."), stop="stop_sequence", mid="a"),
             _line({"type": "system", "subtype": "turn_duration"}), _say(_text("later"), stop="end_turn", mid="b")]
    w = tr.turn_window(lines, KEY)
    assert w.state == tr.ENDED and w.texts == ["Feito."]


def test_a_prompt_queued_while_busy_skips_the_earlier_work():
    lines = [
        _line({"type": "queue-operation", "operation": "enqueue", "content": PROMPT}),
        _say(_text("Terminei a refatoração anterior.\n---\nnot ours"), mid="x"),
        _queued(PROMPT),
        _say(_text("Sim, funcionando."), stop="end_turn", mid="y"),
    ]
    assert tr.turn_window(lines, KEY).texts == ["Sim, funcionando."]


def test_two_utterances_queued_back_to_back_merge_into_the_second():
    lines = [_queued(PROMPT), _queued(OTHER), _say(_text("Respondo as duas.\n---\n..."), stop="end_turn")]
    assert tr.turn_window(lines, KEY).state == tr.MERGED
    other = tr.turn_window(lines, tr.prompt_key(OTHER))
    assert other.state == tr.ENDED and other.texts == ["Respondo as duas.\n---\n..."]


def test_meta_lines_inside_the_turn_are_not_the_next_prompt():
    lines = [
        _user(PROMPT),
        _say(_text("Vou abrir o print."), mid="a"),
        _say(TOOL, mid="a"),
        _user("[Image: original 1080x2400]", isMeta=True),
        _user("<task-notification>done</task-notification>"),
        _say(_text("O botão está cortado.\n---\nDetalhes."), stop="end_turn", mid="b"),
    ]
    assert tr.pick_reply(tr.turn_window(lines, KEY).texts) == "O botão está cortado.\n---\nDetalhes."


def test_without_separator_the_last_text_is_the_reply():
    assert tr.pick_reply(["olhando…", "Tudo certo."]) == "Tudo certo."


def test_a_half_written_line_is_skipped():
    full = _say(_text("Olá, ação concluída."), stop="end_turn")
    cut = full[: full.index("ç".encode()) + 1]
    assert tr.turn_window([_user(PROMPT), full, cut, b"\xff\xfe"], KEY).texts == ["Olá, ação concluída."]


def test_reads_only_after_the_send_and_finds_an_attached_session(tmp_path, monkeypatch):
    monkeypatch.setattr(tr, "CLAUDE_HOME", tmp_path)
    (tmp_path / "sessions").mkdir()  # no sessions file for the attach client's pid
    project = tmp_path / "projects" / "-x"
    project.mkdir(parents=True)
    log = project / "11111111-2222-4333-8444-555555555555.jsonl"
    log.write_bytes(_user(PROMPT) + b"\n" + _say(_text("old answer"), stop="end_turn") + b"\n")
    t = tr.ClaudeTranscript(12345, ["claude", "--settings", "s.json", "attach", "11111111"], PROMPT)
    assert t.found and t.read().texts == []  # what was there before the send is not read
    with log.open("ab") as f:
        f.write(_user(PROMPT) + b"\n" + _say(_text("new answer"), stop="end_turn") + b"\n")
    assert t.read().texts == ["new answer"]


def test_only_a_session_id_comes_out_of_argv():
    assert tr.attached_session(["claude", "attach", "11111111"]) == "11111111"
    assert tr.attached_session(["claude", "--resume", "11111111-2222-4333-8444-555555555555"]) == "11111111-2222-4333-8444-555555555555"
    assert tr.attached_session(["claude", "--api-key", "sk-fake-secret", "attach", "../../etc"]) is None
    assert tr.attached_session(["claude", "attach", "11111111*"]) is None


def test_a_message_from_another_session_does_not_close_our_window():
    cross = "<cross-session-message from=\"uds:/tmp/x.sock\">do X</cross-session-message>"
    lines = [_queued(PROMPT), _queued(cross), _say(TOOL, mid="a"),
             _say(_text("Boa, sim.\n---\nmais"), stop="end_turn", mid="b")]
    w = tr.turn_window(lines, KEY)
    assert w.state == tr.ENDED and w.texts == ["Boa, sim.\n---\nmais"]


def test_something_typed_before_any_reply_does_not_merge_ours():
    lines = [_user(PROMPT), _user("roda os testes"), _say(_text("Respondi."), stop="end_turn")]
    assert tr.turn_window(lines, KEY).texts == ["Respondi."]


def test_a_parked_session_is_followed_into_its_background_job(tmp_path, monkeypatch):
    monkeypatch.setattr(tr, "CLAUDE_HOME", tmp_path)
    (tmp_path / "sessions").mkdir()
    (tmp_path / "sessions" / "23456.json").write_text(json.dumps({"sessionId": "22222222-old", "parkedJobId": "33333333"}))
    project = tmp_path / "projects" / "-x"
    project.mkdir(parents=True)
    (project / "22222222-3333-4444-8555-666666666666.jsonl").write_bytes(b"")
    live = project / "33333333-4444-4555-8666-777777777777.jsonl"
    live.write_bytes(b"")
    t = tr.ClaudeTranscript(23456, ["claude"], PROMPT)
    with live.open("ab") as f:
        f.write(_user(PROMPT) + b"\n" + _say(_text("Chegou, sim."), stop="end_turn") + b"\n")
    assert t.read().texts == ["Chegou, sim."]


def test_an_api_error_line_is_not_the_reply():
    err = _line({"type": "assistant", "isApiErrorMessage": True,
                 "message": {"content": [_text("API Error: blocked")], "stop_reason": "end_turn"}})
    assert tr.turn_window([_user(PROMPT), err], KEY).texts == []
