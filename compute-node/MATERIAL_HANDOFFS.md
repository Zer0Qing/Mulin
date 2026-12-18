# Receive files from Mulin

On the paired computer, update the Mulin node and create the opt-in file in the node’s data directory. The default Linux location is shown below.

```sh
touch ~/.muse-node/accept-handoffs
```

In Mulin, open a saved item in the inbox, choose **Send to computer**, select the original file and paired computer, then send. The receipt shows the saved location within the node workspace. The default workspace is `~/muse-workspace`.

For a larger file, use **Send a file to a computer** in the inbox and select it in the Android file picker. Updated nodes accept files up to 128 MiB and verify the full SHA-256 before saving. Older nodes retain their 10 MiB limit. Select the same file and computer again to check an earlier direct transfer.

Each successful handoff has a directory under `muse-inbox/` with the original bytes and `receipt.json`. Use the original from that folder. If you plan to edit it, make a separate copy so Mulin can still verify the receipt.

**Check receipt** asks the same computer to verify the saved file. Use it after a dropped connection or after stopping the wait on your phone. If the computer has no receipt yet, you can confirm the transfer again. The same delivery ID points to a single copy.

To stop accepting new files, remove the opt-in file. The node checks it before transfer and again before saving the original on the computer. Previously saved files remain available.

```sh
rm ~/.muse-node/accept-handoffs
```

## Process a received document

After the handoff shows as received, Mulin can ask the computer to create a source index for DOCX or XLSX, or make a compressed copy of a PDF. The node needs Python 3 on its path for indexing and qpdf for PDF compression. Both operations read the verified original and publish a separate result. Mulin verifies the result when downloading it and lets you choose where to save it on the phone.

The Word index uses paragraph numbers from the original file, including positions within tables. The spreadsheet index uses worksheet names and cell references, skips hidden worksheets, and reports cached cell values where available. The index has reading and output limits, with a notice when the written index reaches its output limit. PDF compression preserves searchable text and image samples. The receipt reports when the file cannot be made smaller.

## Relay signed material packages

Enable the material package relay on a paired node by creating `accept-material-sync` in the node data directory. Removing the marker pauses transfers, listings, and acknowledgements. The node preserves saved packages and receipts across restarts.

The relay uses the paired node bearer token. Keep the node operator and paired devices in the same trust group. Device fingerprints determine the sender and recipient in the relay protocol.

- `PUT /material-sync/{recipient}/{sha256}` takes a `.muse-material` package of up to 16.5 MiB. The sender signs the recipient fingerprint, archive digest, and byte length. Retries with the same signed metadata and bytes return the original receipt.
- `GET /material-sync/{recipient}` lists pending receipts in digest order and returns a cursor when further pages exist. `GET /material-sync/{recipient}/{sha256}` returns the verified archive. The client verifies the archive signature and files before import.
- `POST /material-sync/{recipient}/{sha256}/ack` requires a signature by the receiving device. An acknowledged delivery disappears from pending listings. Its original archive stays on the node.
