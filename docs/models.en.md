# Connect a model

[简体中文](models.md) | English

Connect a provider in **DSH Web** and choose a model in the conversation. Check whether you are connected to the phone or to a remote host. Available options depend on the DSH version, enabled plugins and account permissions.

## Connect a provider

1. Open **Settings → Models**. Choose **Edit** for a listed provider or **Add model provider** for a new one. If a DeepSeek account prompt appears on first launch, you can use that flow too.
2. For **Third-party model provider**, choose a provider from the catalog and enter the API key when prompted. For **Custom model API**, check the base URL, protocol and model ID.
3. Select **Apply**. In a service address, `localhost` refers to the machine running DSH. For a local instance this is the phone. For a remote instance it is the remote host. Use an address that machine can reach.

## Switch models in a conversation

Tap the current model name or **Select model** next to the message box, or type `/model`. Choose **Model** and adjust **Effort** if available. The change takes effect on the next request. Steps already in progress keep their original settings.

To read screenshots, choose a model that accepts images. For a custom model, expand **Model options → Input types** in the provider’s model list. Select **Image** only if the API supports it. This setting declares an existing capability. To control apps, also follow the [phone control guide](setup-guide.en.md).

If no models are available, check the provider credentials, model list and account permissions. Try a short question without personal information. Check the provider’s terms for billing and data handling. Share only redacted errors when asking for help. Keep keys, sign-in links and exported configuration private.

[Phone control](setup-guide.en.md) · [Data and privacy](disclaimer.en.md) · [User guide](README.en.md)
