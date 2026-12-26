"""CPU tests for Zypher-owned video latent and conditioning encoders."""
import torch

from zypher_video_encoders_v001 import (
    ZypherConditioningEncoderV001,
    ZypherVideoDecoderV001,
    ZypherVideoEncoderV001,
)


def main():
    torch.manual_seed(1101)
    encoder = ZypherVideoEncoderV001()
    decoder = ZypherVideoDecoderV001()
    video = torch.randn(2, 3, 8, 32, 32)
    mean, log_variance = encoder(video)
    assert mean.shape == log_variance.shape == (2, 4, 4, 8, 8)
    latents = encoder.sample(mean, log_variance)
    reconstructed = decoder(latents)
    assert reconstructed.shape == video.shape
    reconstruction_loss = (reconstructed - video.tanh()).square().mean()
    reconstruction_loss.backward()
    assert all(p.grad is not None for p in encoder.parameters())
    assert all(p.grad is not None for p in decoder.parameters())

    conditioner = ZypherConditioningEncoderV001()
    tokens = conditioner.tokenize([
        "anime action, fast camera movement",
        "slow cinematic close-up",
    ])
    # Disable Transformer dropout so this is a deterministic dtype-equivalence test.
    # The model defaults to training mode, where two forwards use different dropout masks.
    conditioner.eval()
    embeddings = conditioner(tokens)
    float_token_embeddings = conditioner(tokens.float())
    torch.testing.assert_close(float_token_embeddings, embeddings)
    assert embeddings.shape == (2, 256)
    embeddings.square().mean().backward()
    assert all(p.grad is not None for p in conditioner.parameters())

    try:
        encoder(torch.randn(1, 4, 8, 32, 32))
        raise AssertionError("invalid input channel count was accepted")
    except ValueError:
        pass
    print(
        "PASS video_latents=%s reconstruction=%s conditioning=%s "
        "backward=ok validation=ok" %
        (tuple(mean.shape), tuple(reconstructed.shape), tuple(embeddings.shape))
    )


if __name__ == "__main__":
    main()
