from herdr_voice import codeswitch


def test_english_dev_words_are_found_in_portuguese():
    assert codeswitch.runs("Fiz o deploy da branch.") == [
        ("pt", "Fiz o "), ("en", "deploy"), ("pt", " da "), ("en", "branch"), ("pt", ".")]


def test_english_runs_stay_together():
    assert ("en", "merge request") in codeswitch.runs("O merge request passou.")


def test_plain_portuguese_has_no_english():
    assert not codeswitch.has_english("Os testes passaram, nenhuma falha na versão atual.")
    assert not codeswitch.has_english("Ação concluída às 14h, tudo certo.")


def test_english_looking_words():
    assert codeswitch.is_english("workflow") and codeswitch.is_english("pushing")
    assert not codeswitch.is_english("casa") and not codeswitch.is_english("2026")
