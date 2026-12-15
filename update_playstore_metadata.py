import json
import os
import sys


def main():
    service_account_json = os.environ.get("PLAY_STORE_JSON_KEY")
    if not service_account_json:
        print("ERROR: PLAY_STORE_JSON_KEY environment variable is missing!", file=sys.stderr)
        sys.exit(1)

    from google.oauth2 import service_account
    from googleapiclient.discovery import build
    from googleapiclient.http import MediaFileUpload

    package_name = "com.royals.voicenotes"

    with open("play_store_listing/title.txt", "r", encoding="utf-8") as f:
        title = f.read().strip()
    with open("play_store_listing/short_description.txt", "r", encoding="utf-8") as f:
        short_desc = f.read().strip()
    with open("play_store_listing/full_description.txt", "r", encoding="utf-8") as f:
        full_desc = f.read().strip()

    print(f"Title ({len(title)} chars): {title}")
    print(f"Short Description ({len(short_desc)} chars): {short_desc}")
    print(f"Full Description ({len(full_desc)} chars)")

    try:
        key_info = json.loads(service_account_json)
    except Exception as e:
        print(f"Error parsing service account JSON: {e}", file=sys.stderr)
        sys.exit(1)

    credentials = service_account.Credentials.from_service_account_info(
        key_info,
        scopes=["https://www.googleapis.com/auth/androidpublisher"],
    )
    service = build("androidpublisher", "v3", credentials=credentials)

    print("Creating Play Store edit transaction...")
    edit = service.edits().insert(body={}, packageName=package_name).execute()
    edit_id = edit["id"]
    print(f"Created edit ID: {edit_id}")

    try:
        listings = service.edits().listings().list(packageName=package_name, editId=edit_id).execute()
        items = listings.get("listings", [])
        languages = [item["language"] for item in items] or ["en-GB"]
        print(f"Detected languages in store listing: {languages}")

        screenshot_dir = "play_store_listing/screenshots"
        screenshot_files = []
        if os.path.exists(screenshot_dir):
            screenshot_files = sorted(
                f for f in os.listdir(screenshot_dir)
                if f.lower().endswith((".png", ".jpg", ".jpeg"))
            )

        for lang in languages:
            print(f"Updating text metadata for language '{lang}'...")
            service.edits().listings().update(
                packageName=package_name,
                editId=edit_id,
                language=lang,
                body={
                    "language": lang,
                    "title": title,
                    "shortDescription": short_desc,
                    "fullDescription": full_desc,
                },
            ).execute()
            print(f"Successfully updated text listing for '{lang}'!")

            if screenshot_files:
                print(f"Updating phone screenshots ({len(screenshot_files)} images) for '{lang}'...")
                try:
                    service.edits().images().deleteall(
                        packageName=package_name,
                        editId=edit_id,
                        language=lang,
                        imageType="phoneScreenshots",
                    ).execute()
                except Exception as del_err:
                    print(f"Notice when clearing screenshots: {del_err}")

                for sc_name in screenshot_files:
                    sc_path = os.path.join(screenshot_dir, sc_name)
                    mime = "image/png" if sc_name.lower().endswith(".png") else "image/jpeg"
                    print(f"Uploading {sc_name}...")
                    media = MediaFileUpload(sc_path, mimetype=mime)
                    service.edits().images().upload(
                        packageName=package_name,
                        editId=edit_id,
                        language=lang,
                        imageType="phoneScreenshots",
                        media_body=media,
                    ).execute()
                    print(f"  Uploaded {sc_name} successfully!")

        print("Committing edit to Google Play Console...")
        try:
            commit_res = service.edits().commit(
                packageName=package_name,
                editId=edit_id,
                changesNotSentForReview=True,
            ).execute()
            print("Committed with changesNotSentForReview=True successfully!")
        except Exception as e:
            print(f"Commit with changesNotSentForReview=True raised: {e}. Retrying without flag...")
            commit_res = service.edits().commit(
                packageName=package_name,
                editId=edit_id,
            ).execute()
            print("Committed successfully!")

        print("SUCCESS: Google Play Store Listing metadata committed!")
        print(commit_res)

    except Exception as e:
        print(f"ERROR during Play Store edit transaction: {e}", file=sys.stderr)
        try:
            service.edits().delete(packageName=package_name, editId=edit_id).execute()
        except Exception as cleanup_err:
            print(f"Could not clean up edit: {cleanup_err}", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
