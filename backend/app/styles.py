"""Music style catalog. The app downloads it from /v1/catalog so the backend stays the single source of truth.

Each style carries a production descriptor used by the prompt builder, so that a style chip in the app
turns into concrete instructions (instruments, groove, tempo range) for the music model.
"""

STYLES: list[dict] = [
    # ---------------- TUNISIA ----------------
    {"id": "mezoued", "region": "tunisia", "names": {"ar": "مزود", "fr": "Mezoued", "en": "Mezoued"},
     "bpm": [96, 124], "descriptor": "Tunisian mezoued: bagpipe-like mezoued lead, darbouka and bendir, tabla, "
     "busy 2/4 and 6/8 street-party groove, raw emotional male vocals with melismatic ornaments"},
    {"id": "rkrouki", "region": "tunisia", "names": {"ar": "ركروكي", "fr": "Rkrouki", "en": "Rkrouki"},
     "bpm": [118, 140], "descriptor": "Tunisian rkrouki: fast driving 6/8 wedding rhythm, darbouka rolls, bendir, "
     "handclaps, mezoued riffs, crowd energy and zgharit ululations"},
    {"id": "gasba", "region": "tunisia", "names": {"ar": "قصبة", "fr": "Gasba", "en": "Gasba"},
     "bpm": [84, 112], "descriptor": "Tunisian bedouin gasba: breathy gasba reed flute lead, deep bendir, "
     "call-and-response vocals, open rural sound, 6/8 sway"},
    {"id": "stambali", "region": "tunisia", "names": {"ar": "سطمبالي", "fr": "Stambali", "en": "Stambali"},
     "bpm": [100, 130], "descriptor": "Tunisian stambali: hypnotic gumbri bass lute, shqashiq metal castanets, "
     "trance 12/8 polyrhythm, chanted repetitive vocals"},
    {"id": "tunisian_chaabi", "region": "tunisia", "names": {"ar": "شعبي تونسي", "fr": "Chaabi tunisien", "en": "Tunisian Chaabi"},
     "bpm": [100, 128], "descriptor": "Tunisian chaabi: violin, oud, darbouka, keyboard with Arabic scales, "
     "festive popular groove, warm singalong chorus"},
    {"id": "tunisian_rap", "region": "tunisia", "names": {"ar": "راب تونسي", "fr": "Rap tunisien", "en": "Tunisian Rap"},
     "bpm": [80, 100], "descriptor": "Tunisian rap: hard trap drums, 808 bass, dark minor piano or oud sample, "
     "punchy Tunisian Derja flow with street slang"},
    {"id": "tunisian_pop", "region": "tunisia", "names": {"ar": "بوب تونسي", "fr": "Pop tunisienne", "en": "Tunisian Pop"},
     "bpm": [96, 122], "descriptor": "modern Tunisian pop: polished pop production, darbouka layered with modern "
     "drums, synth pads, oud hooks, catchy Derja chorus"},
    {"id": "saliha", "region": "tunisia", "names": {"ar": "صالحي", "fr": "Saliha / folklore tunisien", "en": "Saliha (Tunisian folk)"},
     "bpm": [100, 126], "descriptor": "Tunisian saliha folklore: gasba reed flute and zokra, bendir frame drums, "
     "galloping 6/8 rural Bedouin rhythm, call-and-response vocals"},
    # ---------------- ALGERIA ----------------
    {"id": "rai", "region": "algeria", "names": {"ar": "راي", "fr": "Raï (Cheb)", "en": "Cheb Rai"},
     "bpm": [100, 120], "descriptor": "Algerian Cheb rai: synth leads, accordion, derbouka and drum machine, "
     "swinging rai groove, passionate nasal vocals"},
    {"id": "rai_sentimental", "region": "algeria", "names": {"ar": "راي عاطفي", "fr": "Raï sentimental", "en": "Rai Sentimental"},
     "bpm": [84, 104], "descriptor": "sentimental rai: slower rai groove, lush synth strings, saxophone or "
     "accordion answers, heartbroken vocals"},
    {"id": "rai_modern", "region": "algeria", "names": {"ar": "راي عصري", "fr": "Raï moderne", "en": "Modern Rai"},
     "bpm": [100, 124], "descriptor": "modern rai: club drums and 808 bass under the rai groove, autotuned hooks, "
     "synth leads, accordion and darbouka accents"},
    {"id": "chaoui", "region": "algeria", "names": {"ar": "شاوي", "fr": "Chaoui", "en": "Chaoui"},
     "bpm": [110, 135], "descriptor": "Algerian chaoui: gasba flute, bendir, energetic 6/8 dance rhythm, "
     "Aurès mountain vocals"},
    {"id": "kabyle", "region": "algeria", "names": {"ar": "قبائلي", "fr": "Kabyle", "en": "Kabyle"},
     "bpm": [100, 130], "descriptor": "Kabyle music: mandole, bendir, derbouka, flute, joyful 6/8 groove, "
     "group choruses"},
    {"id": "algerian_chaabi", "region": "algeria", "names": {"ar": "شعبي جزائري", "fr": "Chaâbi algérois", "en": "Algerian Chaabi"},
     "bpm": [90, 120], "descriptor": "Algiers chaabi: mandole, banjo, piano, qanun, derbouka, elegant swing, "
     "storytelling male vocals"},
    # ---------------- MOROCCO ----------------
    {"id": "moroccan_chaabi", "region": "morocco", "names": {"ar": "شعبي مغربي", "fr": "Chaabi marocain", "en": "Moroccan Chaabi"},
     "bpm": [120, 150], "descriptor": "Moroccan chaabi: kamanja violin, loutar, taarija and bendir, fast 6/8 "
     "dance groove, call-and-response chorus"},
    {"id": "gnawa", "region": "morocco", "names": {"ar": "كناوة", "fr": "Gnawa", "en": "Gnawa"},
     "bpm": [95, 125], "descriptor": "Gnawa: guembri bass riffs, qraqeb iron castanets, hypnotic 6/8 trance, "
     "chanted group vocals"},
    {"id": "aita", "region": "morocco", "names": {"ar": "عيطة", "fr": "Aïta", "en": "Aita"},
     "bpm": [90, 130], "descriptor": "Moroccan aita: kamanja violin, loutar, taarija, raw powerful cheikhat-style "
     "vocals, accelerating rhythm"},
    {"id": "moroccan_pop", "region": "morocco", "names": {"ar": "بوب مغربي", "fr": "Pop marocaine", "en": "Modern Moroccan Pop"},
     "bpm": [96, 124], "descriptor": "modern Moroccan pop: urban pop beat, Moroccan percussion, autotuned hooks, "
     "Darija lyrics"},
    # ---------------- ARABIC ----------------
    {"id": "egyptian_pop", "region": "arabic", "names": {"ar": "بوب مصري", "fr": "Pop égyptienne", "en": "Egyptian Pop"},
     "bpm": [96, 124], "descriptor": "Egyptian pop: maqsum rhythm, tabla, string section, accordion, bright "
     "catchy chorus"},
    {"id": "lebanese_pop", "region": "arabic", "names": {"ar": "بوب لبناني", "fr": "Pop libanaise", "en": "Lebanese Pop"},
     "bpm": [96, 122], "descriptor": "Lebanese pop: dabke-flavored percussion, oud, buzuq, polished modern pop "
     "production"},
    {"id": "khaliji", "region": "arabic", "names": {"ar": "خليجي", "fr": "Khaliji", "en": "Khaliji"},
     "bpm": [90, 115], "descriptor": "Khaliji: oud, qanun, mirwas drums, deep handclaps, Gulf 6/8 groove"},
    {"id": "tarab", "region": "arabic", "names": {"ar": "طرب عربي", "fr": "Tarab arabe", "en": "Arabic Tarab"},
     "bpm": [70, 100], "descriptor": "classical Arabic tarab: takht ensemble with oud, qanun, nay, riq and violins, "
     "maqam-based melody, emotional long phrases"},
    # ---------------- INTERNATIONAL ----------------
    {"id": "pop", "region": "international", "names": {"ar": "بوب", "fr": "Pop", "en": "Pop"}, "bpm": [100, 124],
     "descriptor": "modern pop: punchy drums, bright synths, big hook-driven chorus"},
    {"id": "rock", "region": "international", "names": {"ar": "روك", "fr": "Rock", "en": "Rock"}, "bpm": [110, 150],
     "descriptor": "rock: distorted guitars, live drums, bass guitar, anthemic chorus"},
    {"id": "rap", "region": "international", "names": {"ar": "راب", "fr": "Rap", "en": "Rap"}, "bpm": [80, 100],
     "descriptor": "hip-hop: boom-bap or trap drums, deep bass, sampled loop, confident flow"},
    {"id": "rnb", "region": "international", "names": {"ar": "آر أند بي", "fr": "R&B", "en": "R&B"}, "bpm": [70, 100],
     "descriptor": "R&B: smooth keys, soft drums, sub bass, silky layered vocals"},
    {"id": "jazz", "region": "international", "names": {"ar": "جاز", "fr": "Jazz", "en": "Jazz"}, "bpm": [90, 160],
     "descriptor": "jazz: upright bass, brushed drums, piano, saxophone, swing feel"},
    {"id": "blues", "region": "international", "names": {"ar": "بلوز", "fr": "Blues", "en": "Blues"}, "bpm": [70, 110],
     "descriptor": "blues: 12-bar blues, electric guitar licks, shuffle groove"},
    {"id": "reggae", "region": "international", "names": {"ar": "ريغي", "fr": "Reggae", "en": "Reggae"}, "bpm": [70, 90],
     "descriptor": "reggae: offbeat skank guitar, one-drop drums, deep bass"},
    {"id": "afrobeat", "region": "international", "names": {"ar": "أفروبيت", "fr": "Afrobeat", "en": "Afrobeat"}, "bpm": [100, 120],
     "descriptor": "afrobeats: log drums, syncopated percussion, warm guitars, dancefloor groove"},
    {"id": "edm", "region": "international", "names": {"ar": "إي دي إم", "fr": "EDM", "en": "EDM"}, "bpm": [124, 132],
     "descriptor": "EDM: festival synth leads, side-chained bass, build-ups and drops"},
    {"id": "house", "region": "international", "names": {"ar": "هاوس", "fr": "House", "en": "House"}, "bpm": [120, 128],
     "descriptor": "house: four-on-the-floor kick, offbeat hats, piano stabs, deep bass"},
    {"id": "techno", "region": "international", "names": {"ar": "تكنو", "fr": "Techno", "en": "Techno"}, "bpm": [125, 140],
     "descriptor": "techno: driving kick, hypnotic synth sequences, dark warehouse atmosphere"},
    {"id": "classical", "region": "international", "names": {"ar": "كلاسيكي", "fr": "Classique", "en": "Classical"}, "bpm": [60, 120],
     "descriptor": "classical: orchestral strings, woodwinds, piano, dynamic phrasing"},
    {"id": "cinematic", "region": "international", "names": {"ar": "سينمائي", "fr": "Cinématique", "en": "Cinematic"}, "bpm": [60, 110],
     "descriptor": "cinematic: epic orchestra, taiko and hybrid percussion, rising strings, choir"},
]

INSTRUMENTS: list[dict] = [
    {"id": i, "names": n} for i, n in [
        ("mezoued", {"ar": "مزود", "fr": "Mezoued", "en": "Mezoued (bagpipe)"}),
        ("gasba", {"ar": "قصبة", "fr": "Gasba", "en": "Gasba flute"}),
        ("darbouka", {"ar": "دربوكة", "fr": "Darbouka", "en": "Darbouka"}),
        ("bendir", {"ar": "بندير", "fr": "Bendir", "en": "Bendir"}),
        ("oud", {"ar": "عود", "fr": "Oud", "en": "Oud"}),
        ("qanun", {"ar": "قانون", "fr": "Qanoun", "en": "Qanun"}),
        ("nay", {"ar": "ناي", "fr": "Ney", "en": "Nay"}),
        ("violin", {"ar": "كمنجة", "fr": "Violon", "en": "Violin"}),
        ("gumbri", {"ar": "قمبري", "fr": "Guembri", "en": "Gumbri"}),
        ("mandole", {"ar": "ماندول", "fr": "Mandole", "en": "Mandole"}),
        ("accordion", {"ar": "أكورديون", "fr": "Accordéon", "en": "Accordion"}),
        ("saxophone", {"ar": "ساكسفون", "fr": "Saxophone", "en": "Saxophone"}),
        ("piano", {"ar": "بيانو", "fr": "Piano", "en": "Piano"}),
        ("acoustic_guitar", {"ar": "قيتارة", "fr": "Guitare acoustique", "en": "Acoustic guitar"}),
        ("electric_guitar", {"ar": "قيتارة كهربائية", "fr": "Guitare électrique", "en": "Electric guitar"}),
        ("electronic_bass", {"ar": "باص إلكتروني", "fr": "Basse électronique", "en": "Electronic bass"}),
        ("808", {"ar": "808", "fr": "808", "en": "808 bass"}),
        ("synth", {"ar": "سانتي", "fr": "Synthé", "en": "Synth"}),
        ("strings", {"ar": "وتريات", "fr": "Cordes", "en": "String section"}),
        ("orchestra", {"ar": "أوركسترا", "fr": "Orchestre", "en": "Orchestra"}),
        ("modern_drums", {"ar": "درامز حديث", "fr": "Batterie moderne", "en": "Modern drums"}),
        ("handclaps", {"ar": "تصفيق", "fr": "Claps", "en": "Handclaps"}),
        ("choir", {"ar": "كورال", "fr": "Chœur", "en": "Choir"}),
    ]
]

LANGUAGES: list[dict] = [
    {"id": "tn", "names": {"ar": "تونسي", "fr": "Tunisien (Derja)", "en": "Tunisian Derja"}},
    {"id": "dz", "names": {"ar": "دارجة جزائرية", "fr": "Darija algérienne", "en": "Algerian Darija"}},
    {"id": "ma", "names": {"ar": "دارجة مغربية", "fr": "Darija marocaine", "en": "Moroccan Darija"}},
    {"id": "eg", "names": {"ar": "مصري", "fr": "Égyptien", "en": "Egyptian Arabic"}},
    {"id": "lb", "names": {"ar": "لبناني", "fr": "Libanais", "en": "Lebanese Arabic"}},
    {"id": "msa", "names": {"ar": "عربية فصحى", "fr": "Arabe standard", "en": "Standard Arabic"}},
    {"id": "fr", "names": {"ar": "فرنسية", "fr": "Français", "en": "French"}},
    {"id": "en", "names": {"ar": "إنجليزية", "fr": "Anglais", "en": "English"}},
    {"id": "es", "names": {"ar": "إسبانية", "fr": "Espagnol", "en": "Spanish"}},
    {"id": "it", "names": {"ar": "إيطالية", "fr": "Italien", "en": "Italian"}},
    {"id": "tr", "names": {"ar": "تركية", "fr": "Turc", "en": "Turkish"}},
]

LANGUAGE_PROMPT_NAMES = {
    "tn": "Tunisian Arabic (Derja / Tounsi), written in Arabic script",
    "dz": "Algerian Darija, written in Arabic script",
    "ma": "Moroccan Darija, written in Arabic script",
    "eg": "Egyptian Arabic, written in Arabic script",
    "lb": "Lebanese Arabic, written in Arabic script",
    "msa": "Modern Standard Arabic (Fusha)",
    "fr": "French", "en": "English", "es": "Spanish", "it": "Italian", "tr": "Turkish",
}

SONG_TYPES = ["complete", "story", "romantic", "sad", "social", "protest", "comedy", "wedding", "children",
              "patriotic", "rap", "freestyle", "anthem_chorus", "family_names", "religious", "motivational"]

MOODS = ["happy", "sad", "romantic", "nostalgic", "angry", "hopeful", "festive", "melancholic", "epic", "calm",
         "dark", "playful"]

KEYS = ["auto"] + [f"{n} {q}" for n in ["C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"]
                   for q in ["major", "minor"]] + ["Maqam Bayati", "Maqam Hijaz", "Maqam Rast", "Maqam Saba",
                                                    "Maqam Kurd", "Maqam Nahawand"]

VOCALS = ["male", "female", "duet", "group", "male_with_female_backing", "female_with_male_backing", "none"]

STYLE_BY_ID = {s["id"]: s for s in STYLES}
INSTRUMENT_BY_ID = {i["id"]: i for i in INSTRUMENTS}


def catalog() -> dict:
    return {"styles": STYLES, "instruments": INSTRUMENTS, "languages": LANGUAGES, "song_types": SONG_TYPES,
            "moods": MOODS, "keys": KEYS, "vocals": VOCALS}
