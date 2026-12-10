"""Lyrics used by the singer lab (written for the tests, no copyright issue)."""
FR_A = """[Verse]
Sous la lumière du soir qui tombe
Je marche seul au bord de l'eau
Ton nom résonne comme une onde
Et le vent chante tout là-haut

[Chorus]
Reste avec moi jusqu'à l'aurore
On danse encore, on danse encore
"""
# same song, different words (Replace lyrics, keep the music)
FR_B = """[Verse]
Dans les ruelles de Sidi Bou Saïd
Le ciel est bleu comme ton regard
La mer murmure une mélodie
Je t'attendrai même s'il est tard

[Chorus]
Viens danser jusqu'au matin
Prends ma main, prends ma main
"""
# FR_A with one line changed (Magic Replace of one phrase)
MAGIC_OLD = "Reste avec moi jusqu'à l'aurore"
MAGIC_NEW = "Chante avec moi sous les étoiles"
FR_A_MAGIC = FR_A.replace(MAGIC_OLD, MAGIC_NEW)

TN_A = """[Verse]
يا ليل طول وخلي القمر يسهر
نغني للبلاد ونفرح أكثر
تونس يا أحلى الدنيا
فيك الفرحة والحب يكبر

[Chorus]
يا لالة يا لالة
قلبي معاك يا لالة
"""
TN_B = """[Verse]
في سيدي بوسعيد البحر أزرق
والياسمين في الشباك يعبق
نمشي في المدينة نغني
والقلب بالفرحة يدق

[Chorus]
يا لالة يا لالة
قلبي معاك يا لالة
"""


def words(text):
    import re
    out = []
    for line in text.splitlines():
        if line.startswith("["):
            continue
        out += [w for w in re.findall(r"[\w']+", line.lower())]
    return out
