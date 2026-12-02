"""Download local speech models explicitly; no network is used to load them at inference time."""
import argparse
from pathlib import Path
import shutil
import sys
from tempfile import TemporaryDirectory

from faster_whisper.utils import download_model
from huggingface_hub import snapshot_download


MMS_MODELS = {
    "mal": "893b8c6442d6a630896d1d3ac0f429094ddfae82",
    "eng": "c71de0fe7204c83f1c10820a7d696d0b450048ba",
}
MMS_FILES = ("config.json", "model.safetensors", "tokenizer_config.json", "vocab.json", "special_tokens_map.json")
MALAYALAM_MODELS = {
    "medium-ml-rmft": (
        "adalat-ai/whisper-medium-ml-rmft",
        "473dbcfe05ab7f8eeafad3e9d8c72b1b56d453b4",
        "whisper-medium-ml-rmft-int8",
    ),
    "small-malayalam-v2": (
        "arjunshajitech/whisper-small-malayalam-v2",
        "54fa40887457cca71012de70ef48524258bd60e2",
        "whisper-malayalam-converted",
    ),
}
VEGAM_REPO = ("kurianbenoy/vegam-whisper-medium-ml", "21334192f79d87cc05fe4253d7d839b5a42c33bf")
WHISPER_FILES = (
    "config.json", "generation_config.json", "model.safetensors", "tokenizer*", "merges.txt",
    "vocab.json", "added_tokens.json", "normalizer.json", "special_tokens_map.json", "preprocessor_config.json",
)


def prepare_malayalam(root: Path, variant: str) -> None:
    if variant == "vegam-medium-ml":
        output = root / "whisper-vegam-medium-fixed"
        if all((output / filename).is_file() for filename in ("model.bin", "config.json", "tokenizer.json")):
            return
        with TemporaryDirectory(dir=root) as temp:
            staged = Path(temp) / "vegam"
            snapshot_download(
                VEGAM_REPO[0],
                revision=VEGAM_REPO[1],
                allow_patterns=("config.json", "model.bin", "vocabulary.txt"),
                local_dir=staged,
            )
            # Supply standard Whisper multilingual tokenizer & feature config so offline loading never queries HF Hub.
            for helper in ("tokenizer.json", "preprocessor_config.json"):
                source = root / "whisper-small" / helper
                if source.is_file():
                    shutil.copy2(source, staged / helper)
            staged.rename(output)
        return

    repo_id, revision, folder_name = MALAYALAM_MODELS[variant]
    output = root / folder_name
    if all((output / filename).is_file() for filename in ("model.bin", "tokenizer.json", "preprocessor_config.json")):
        return
    from ctranslate2.converters import TransformersConverter
    from transformers import WhisperFeatureExtractor, WhisperTokenizerFast

    with TemporaryDirectory(dir=root) as temp:
        temporary = Path(temp)
        original = temporary / "source"
        converted = temporary / "converted"
        snapshot_download(
            repo_id, revision=revision,
            allow_patterns=WHISPER_FILES, local_dir=original,
        )
        TransformersConverter(str(original)).convert(str(converted), quantization="int8")
        WhisperTokenizerFast.from_pretrained(original, local_files_only=True).save_pretrained(converted)
        WhisperFeatureExtractor.from_pretrained(original, local_files_only=True).save_pretrained(converted)
        converted.rename(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, default=Path("../.tooling/speech-models"))
    parser.add_argument("--whisper", choices=("base", "small", "medium", "large-v3-turbo"), default="small")
    parser.add_argument(
        "--malayalam-model",
        choices=("medium-ml-rmft", "vegam-medium-ml", "small-malayalam-v2"),
        default="medium-ml-rmft",
    )
    parser.add_argument("--mms", action="store_true", help="Also prepare Meta MMS for non-commercial use (CC BY-NC 4.0)")
    parser.add_argument("--shared-malayalam", action="store_true", help="Skip the Malayalam-tuned model")
    args = parser.parse_args()
    root = args.directory.resolve()
    root.mkdir(parents=True, exist_ok=True)
    download_model(args.whisper, output_dir=str(root / f"whisper-{args.whisper}"))
    print(f"Whisper {args.whisper} is ready.")
    if not args.shared_malayalam:
        prepare_malayalam(root, args.malayalam_model)
        print(f"Malayalam Whisper ({args.malayalam_model}) is ready.")
    if args.mms:
        for language, revision in MMS_MODELS.items():
            snapshot_download(
                f"facebook/mms-tts-{language}", revision=revision, allow_patterns=MMS_FILES,
                local_dir=root / f"facebook-mms-{language}",
            )
            print(f"MMS {language} is ready for non-commercial use (CC BY-NC 4.0).")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"Preparation failed: {type(exc).__name__}", file=sys.stderr)
        sys.exit(1)
