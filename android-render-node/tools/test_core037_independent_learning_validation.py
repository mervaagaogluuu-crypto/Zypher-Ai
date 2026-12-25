from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'app/src/main/java/studio/zypher/rendernode'
MAIN = (JAVA / 'MainActivity.kt').read_text(encoding='utf-8')
SOURCE = (JAVA / 'IndependentLearningValidation.kt').read_text(encoding='utf-8')

required = [
    'UNABHÄNGIGE LERNVALIDIERUNG STARTEN',
    'IndependentLearningValidation(File(filesDir, "zypher-training"))',
    'fun run(): Result',
    'learner.evaluate(before, samples)',
    'persistenceMse',
    'zeroMse',
    'before.sha256 == reloaded.sha256',
    'stepsBefore == stepsAfter',
    'GENERALISIERUNGSINDIZ',
]
missing = [item for item in required if item not in SOURCE and item not in MAIN]
if missing:
    raise SystemExit('Independent learning validation contract missing: ' + ', '.join(missing))
for forbidden in ['learner.save()', 'learner.train(']:
    if forbidden in SOURCE:
        raise SystemExit('Read-only validator contains forbidden mutation: ' + forbidden)
if 'observeWithHoldout(bitmap, false)' not in SOURCE:
    raise SystemExit('Holdout samples are not collected with training disabled')
print('CORE 0.37 INDEPENDENT LEARNING VALIDATION CONTRACT PASS')