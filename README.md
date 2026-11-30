# Manage My Contractors 2.2.0 for IdentityIQ 8.4+

**Download:** [IIQ-Manage-My-Contractors-2.2.0.zip](releases/IIQ-Manage-My-Contractors-2.2.0.zip). Upload it in IdentityIQ under **Gear → Plugins → New**.

## Screenshots

**Extend an end date**

![Extend an end date](assets/images/mmc-extend.png)

**Re-enable disabled accounts**

![Re-enable disabled accounts](assets/images/mmc-accounts.png)

Open `Preview.html` in a browser to try the screens with sample data.

A self-service page where managers can:
- see the contractors (or any identity type) they own,
- extend end dates,
- re-enable accounts that were disabled by mistake,
- disable people when an engagement ends.

All settings live on the plugin card. There are no custom objects to import.

Open **Preview.html** in a browser to try the screens offline with sample data.

## Install

1. **Check compatibility (recommended).** With JDK 11 or later, run this on a copy of your server's libraries:
   `java support/VerifyIiq.java IIQ-Manage-My-Contractors-2.2.0.zip /path/to/identityiq/WEB-INF/lib`
   It confirms that every IdentityIQ class and method the plugin uses exists in your version. It changes nothing.
2. **Upload the plugin.** Go to **Gear → Plugins → New** and upload the ZIP.
3. **Configure it.** Go to **Gear → Plugins → Manage My Contractors → Configure**. At minimum, set:
   - **Who to list: identity types**, e.g. `contractor`.
   - **End date: identity attribute**, e.g. `endDate`.
   - **End date: format**: for example `12/27/2026` is `MM/dd/yyyy`. Dates such as `1/5/2026` are also read with that setting.
4. **Add the menu link.** The plugin imports its QuickLink, **Manage My Contractors**, on first install. Then go to **Gear → Global Settings → Quicklink Populations**, open **Manager** (or the population your users belong to), tick **Manage My Contractors**, click **Configure** and choose **For Self**, then **Save**. Sign out and back in to see it. The QuickLink deliberately carries no population settings, so installing or upgrading the plugin never writes Quicklink Population entries itself. Re-importing QuickLinks with population settings can leave broken entries that stop every QuickLink from working.

If a setting is wrong (for example, a workflow name that doesn't exist), the page shows a yellow banner listing what to fix.

**Upgrading from an earlier version:** IdentityIQ leaves settings added in a new version empty, and an empty checkbox reads as off. After upgrading, open **Configure** and check the newer settings, in particular *sync to applications* and *mark for refresh*.

## What managers can do

Select a person to open their panel. **Extend** and **Accounts** are tabs, and **Disable** is always at the top of the panel, so nothing needs scrolling to reach. Long lists of people or accounts scroll in place.

| Action | What happens |
| --- | --- |
| **Extend end date** | Quick options (e.g. +3 months) or any date up to the latest allowed date. Where the date is written depends on **End date source: update mode**; see below. |
| **Re-enable accounts** | Lists the person's accounts with their status. Disabled accounts can be re-enabled **only when the end date is in the future**, so the manager extends first. The request goes through the provisioning workflow (default: out-of-the-box **LCM Provisioning**), so it appears in Access Requests and is audited. |
| **Disable** | Asks for a reason, then starts your **Disable: workflow name**. If that setting is empty, the person's enabled accounts are disabled through the provisioning workflow. Optionally sets the end date to today. |

## Where the end date comes from (update mode)

| Mode | Use when | Behaviour |
| --- | --- | --- |
| `identity` (default) | IdentityIQ is the source of the end date | Writes the identity attribute. |
| `application` | The date comes from a connected source that accepts updates, e.g. SuccessFactors | Sets the configured account attribute through the provisioning workflow. Also updates the identity immediately if **also update the identity now** is on. |
| `workflow` | The source is read-only or needs a ticket (e.g. HR must approve) | Starts your workflow with `identityName`, `requester`, `endDate` (yyyy-MM-dd), `endDateFormatted` and `previousEndDate`. |

**Why this matters.** If the end date comes from SuccessFactors, Workday or another source, the next aggregation reads the date from that source again. A date changed only in IdentityIQ goes back to the old one. Use `application` or `workflow` mode, or attribute sync below, so the source holds the new date too.

**Sync to applications** (`syncToApplications`, off by default). Whenever the identity's end date is updated (an extension, or a disable that sets the end date to today), the plugin refreshes that person with only *Synchronize attributes* on. IdentityIQ then pushes the new date to every target configured on the end date attribute in **Identity Mappings**, for example the SuccessFactors end date field or `accountExpires` in Active Directory. Attribute promotion stays off for this refresh, so it cannot read the old date back. Only accounts the person already has are updated. It works with `identity` mode, and with `application` mode when *also update the identity now* is on. Don't point a target at the same application that `application` mode already updates, or the date is sent twice.

**Mark for refresh** (`markNeedsRefresh`, on by default). Sets `needsRefresh` after the end date changes, and again after the sync, which clears it. Your regular Identity Refresh task that only processes identities needing refresh then still picks the person up.

## Audit events

Every action is recorded as an IdentityIQ audit event with application **Manage My Contractors**. Search for them under **Intelligence → Advanced Analytics → Audit Search**.

| Action | string1 | string2 | string3 |
| --- | --- | --- | --- |
| `Manage My Contractors - Extend End Date` | previous date | new date | update mode |
| `Manage My Contractors - Enable Accounts` | applications | end date | |
| `Manage My Contractors - Disable` | reason | workflow used | |

## Security

Every request is checked on the server. A user can only see or change identities where they are the **manager** (or **administrator**, per the setting) and the identity matches the configured types. It doesn't matter what the browser sends.

## Upgrading from Contractor Manager 1.x

This is a new plugin (`ManageMyContractors`). After 2.0 is working:
- uninstall the old `contractor_manager` plugin,
- delete its old QuickLink and the `Contractor Manager Config` custom object.

The old edit-details and reassign-manager features are gone. Manager changes now live in the separate **Manager Transition** plugin.

## Building from source

The source is in `development/src`. Run `development/build.sh /path/to/identityiq/WEB-INF`, then re-zip the folder.

## Contributing

Contributions are welcome. If you have a suggestion that would make this better, fork the repo and create a pull request, or open an issue with the tag `enhancement`.

1. Fork the project
2. Create your feature branch (`git checkout -b feature/AmazingFeature`)
3. Commit your changes (`git commit -m 'Add some AmazingFeature'`)
4. Push to the branch (`git push origin feature/AmazingFeature`)
5. Open a pull request

## License

Distributed under the MIT License. See `LICENSE.txt` for more information.

## Discuss

[Click here](https://developer.sailpoint.com/discuss/c/colab/colab-iiq-plugins/62) to discuss this plugin with other users in the SailPoint Developer Community.
