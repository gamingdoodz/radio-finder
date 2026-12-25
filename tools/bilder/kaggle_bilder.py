# Läuft bei Kaggle (kostenlose Grafikkarte): erzeugt Themenbilder (KI) nach /kaggle/working. Modell SDXL base 1.0 (OpenRAIL++-M, kommerziell erlaubt).
import subprocess, sys
subprocess.run([sys.executable, "-m", "pip", "-q", "install", "diffusers", "transformers", "accelerate"], check=True)
import torch
from diffusers import StableDiffusionXLPipeline
pipe = StableDiffusionXLPipeline.from_pretrained("stabilityai/stable-diffusion-xl-base-1.0", torch_dtype=torch.float16, variant="fp16").to("cuda")
themen = {
 "rock": "photo of a rock singer with an electric guitar on stage, dramatic stage lights, smoke, cinematic",
 "hitmix": "photo of a cheering crowd at an open-air music festival at sunset, colorful lights",
 "kinder": "photo of happy children dancing in a bright living room with balloons",
 "weihnachten": "photo of a cozy christmas market at night with warm lights and falling snow",
 "sommer": "photo of a sunny beach with palm trees and turquoise sea, summer vibes",
 "schlager": "photo of a smiling couple dancing at a village party with string lights at dusk",
}
for k, p in themen.items():
    img = pipe(p + ", realistic photograph, high quality, no text, no logo", num_inference_steps=25, height=768, width=768).images[0]
    img.resize((512, 512)).save(f"/kaggle/working/{k}.jpg", quality=85); print(k, flush=True)
