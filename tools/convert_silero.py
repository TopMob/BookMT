import io
import re
import zipfile

import torch


class Homographs(torch.nn.Module):
    def __init__(self, solver):
        super().__init__()
        self.bert = solver.model.bert
        self.classifier = solver.model.homo_clf
        self.start = solver.tokenizer.homo_start_id
        self.end = solver.tokenizer.homo_end_id

    def forward(self, ids):
        weights = self.bert.embeddings.word_embeddings.weight
        vectors = self.bert.scale * (weights[ids].float() - self.bert.zero_point)
        hidden = self.bert(None, None, None, None, None, vectors)[0]
        start = (ids == self.start).float()
        mask = (start - (ids == self.end).float()).cumsum(1) - start
        marker = (hidden * start.unsqueeze(2)).sum(1)
        word = (hidden * mask.unsqueeze(2)).sum(1) / mask.sum(1, keepdim=True)
        return self.classifier(torch.cat((marker, word), dim=1))


class WordStress(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.register_buffer("vectors", torch.cat((torch.zeros(1, 16), model.embedding.weight)))
        self.stress = model.stress_clf
        self.yo = model.yo_clf

    def forward(self, ids):
        x = self.vectors[ids].sum(1) / (ids > 0).float().sum(1, keepdim=True)
        return torch.softmax(self.stress(x), 1), torch.softmax(self.yo(x), 1)


def export(model, sample, outputs, path):
    traced = torch.jit.trace(model.eval(), sample, check_trace=False)
    torch.onnx.export(traced, sample, str(path), dynamo=False, opset_version=17,
                      input_names=["ids"], output_names=outputs,
                      dynamic_axes={"ids": {0: "batch", 1: "length"}})


def phrases(solver):
    for word, regex in solver.compiled_phrases.items():
        for group in regex.pattern.split("|(?P<"):
            name, variants = group.removeprefix("(?P<").split(r">(?<![а-яА-ЯёЁ\-])(?:")
            if not variants.endswith(r")(?![а-яА-ЯёЁ\-]))"):
                raise ValueError(f"Unexpected phrase pattern for {word}")
            index = next(i for i, c in enumerate(name) if c.isupper())
            form = name[:index] + "+" + name[index:].lower()
            for variant in variants.removesuffix(r")(?![а-яА-ЯёЁ\-]))").split("|"):
                literal = re.sub(r"\\(.)", r"\1", variant)
                marker = f"[HOMO] {word} [/HOMO]"
                if literal.count(marker) == 1:
                    yield word, form, literal.replace(marker, "#")


def convert(wheel, dest, write_table):
    torch.set_num_threads(1)
    with zipfile.ZipFile(wheel) as package:
        archive = io.BytesIO(package.read("silero_stress/data/accentor.pt"))
    accentor = torch.package.PackageImporter(archive).load_pickle("accentor_models", "accentor")
    solver = accentor.homosolver
    words = accentor.accentor
    ids = torch.tensor([solver.tokenizer("Это [HOMO] замок [/HOMO] на двери.")])
    export(Homographs(solver), ids, ["logit"], dest / "context.onnx")
    export(WordStress(words.model), torch.tensor([[2, 3, 4], [1, 2, 0]]),
           ["stress", "yo"], dest / "word.onnx")

    write_table({k: str(v) for k, v in solver.tokenizer.vocab.items()}, dest / "tokens.bin")
    write_table({k: str(v + 1) for k, v in words.model.embedding.ngram_dict.items()}, dest / "ngrams.bin")
    rules = {}
    for word, form, literal in phrases(solver):
        rules.setdefault(word, []).append((form, literal.lower()))
    forms = {}
    with (dest / "phrases.bin").open("wb") as out:
        for word in sorted(solver.homodict.keys() | rules.keys()):
            variants = " ".join(sorted(solver.homodict.get(word, [])))
            start = out.tell()
            for form, literal in rules.get(word, []):
                out.write(f"{form}\t{literal}\n".encode())
            forms[word] = f"{variants}\t{start}\t{out.tell() - start}"
    write_table(forms, dest / "forms.bin")
    exceptions = {}
    for word, (stress, yo) in words.exceptions.items():
        form = word if yo < 0 else word[:yo] + "ё" + word[yo + 1:]
        exceptions[word] = form[:stress] + "+" + form[stress:]
    write_table(exceptions, dest / "exceptions.bin")
