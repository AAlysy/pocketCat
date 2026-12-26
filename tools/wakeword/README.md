# Détecteur « Hey Pixel »

Le wake word anglais prêt à l'emploi (sherpa-onnx, modèle gigaspeech) ratait « Hey Pixel » dit par des voix
françaises (12 sur 60 au mieux). Celui-ci est entraîné sur des voix de synthèse françaises (Piper) et anglaises,
par-dessus l'empreinte vocale d'openWakeWord (`melspectrogram.onnx`, `embedding_model.onnx`, Apache 2.0).

1. `python gen.py 0` et `python gen.py 1` : génèrent les phrases (voix Piper dans `vits-piper-*/`, depuis les releases de sherpa-onnx < 2)
2. `python features.py` : ajoute bruit, écho, musique, puis calcule les empreintes (`f.pkl`)
3. `python fit.py` : entraîne sans les voix siwis et tom, et mesure sur elles
4. `python final.py` : entraîne sur tout et écrit `hey_pixel.onnx` → `app/src/main/assets/wakeword/`

Mesures sur deux voix françaises jamais entendues (seuil 0,7, 30 appels, 72 phrases pièges) : 22 à 24 appels
détectés, 2 ou 3 fausses alertes. Aucune vraie voix n'a encore servi : enregistrer de vrais « Hey Pixel » est la
prochaine amélioration. Pour régler la sensibilité : `THRESHOLD` dans `Voice.kt` (plus bas = plus sensible).
