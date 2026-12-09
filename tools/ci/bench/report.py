import json, sys
rows = [json.loads(l) for l in open(sys.argv[1])]
cols = ["label", "case", "threads", "lm_s", "lm_cot_s", "lm_codes_s", "synth_load_s", "text_enc_s", "dit_s", "vae_s",
        "mp3_write_s", "total_s", "lm_rss_mb", "synth_rss_mb", "mp3_duration", "mp3_ok"]
print("| " + " | ".join(cols) + " |")
print("|" + "---|" * len(cols))
for r in sorted(rows, key=lambda r: (r["case"], r["threads"], r["label"])):
    print("| " + " | ".join(str(r.get(c, "")) for c in cols) + " |")
