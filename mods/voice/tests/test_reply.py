from herdr_voice import reply


def test_spoken_part_is_before_the_separator():
    assert reply.spoken_part("Os testes passaram.\n\n---\n\n42 testes, nenhuma falha.") == "Os testes passaram."


def test_spoken_part_across_text_blocks_and_tools():
    # What a long agent turn looks like: spoken part + details, then tool calls, then a closing line.
    answer = "Tô te ouvindo, sim.\n\n---\n\nDetalhes.\n\nPronto, avisei o agente."
    assert reply.spoken_part(answer) == "Tô te ouvindo, sim."


def test_inline_separator():
    assert reply.spoken_part("Tudo certo. --- Detalhes depois.") == "Tudo certo."


def test_without_separator_takes_two_sentences():
    assert reply.spoken_part("One. Two! Three? Four.") == "One. Two!"


def test_leading_separator_is_skipped():
    assert reply.spoken_part("---\nOnly details here. And more. Last.") == "Only details here. And more."


def test_speakable_drops_markdown_and_code():
    text = "**Done**: see `main.py` and [the MR](https://x/y).\n```\ncode\n```\n- item"
    assert reply.speakable(text, "en") == "Done: see main.py and the MR. item"


def test_speakable_cuts_long_text_at_a_sentence():
    spoken = reply.speakable(("This is a sentence. " * 40).strip())
    assert len(spoken) <= reply.MAX_SPOKEN_CHARS
    assert spoken.endswith(".")


def test_prompt_has_transcript_language_and_a_one_word_marker():
    pt = reply.voice_prompt("qual o status?", "pt")
    assert pt.startswith("🎙 qual o status?")
    assert "português" in pt
    marker = reply.prompt_marker("pt")
    assert " " not in marker and pt.endswith(marker)
    assert "English" in reply.voice_prompt("status?", "en")


def test_mr_is_spelled_out_in_portuguese_only():
    assert reply.speakable("Abri o MR e revisei os MRs.") == "Abri o eme erre e revisei os eme erres."
    assert reply.speakable("Mr. Smith opened the MR.", "en") == "Mr. Smith opened the MR."
    assert reply.speakable("o mr ficou") == "o mr ficou"  # case-sensitive: only the abbreviation


def test_the_side_talk_hint_comes_only_with_the_wake_word_and_keeps_the_marker():
    plain = reply.voice_prompt("qual o status?", "pt")
    hinted = reply.voice_prompt("qual o status?", "pt", side_talk=True)
    assert "[ignorado]" not in plain and "[ignorado]" in hinted
    assert hinted.endswith(reply.prompt_marker("pt")) and plain.endswith(reply.prompt_marker("pt"))
    assert "[ignored]" in reply.voice_prompt("status?", "en", side_talk=True)
