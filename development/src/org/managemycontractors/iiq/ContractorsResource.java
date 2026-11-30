package org.managemycontractors.iiq;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.ws.rs.*;
import sailpoint.api.SailPointContext;
import sailpoint.api.Workflower;
import sailpoint.authorization.UnauthorizedAccessException;
import sailpoint.object.*;
import sailpoint.object.ProvisioningPlan.AccountRequest;
import sailpoint.object.ProvisioningPlan.AttributeRequest;
import sailpoint.rest.plugin.AllowAll;
import sailpoint.rest.plugin.BasePluginResource;
import sailpoint.tools.GeneralException;
import sailpoint.tools.Util;

/**
 * Manage My Contractors: managers see the people they own, extend end dates, re-enable
 * accounts through the standard provisioning workflow, and disable people.
 * Every setting comes from the plugin card (Gear > Plugins > Manage My Contractors > Configure).
 * Every write is checked against the same ownership rules used for the list.
 */
@Path("manage-my-contractors")
@Produces("application/json")
public class ContractorsResource extends BasePluginResource {
    static final String PLUGIN = "ManageMyContractors";
    static final String DISPLAY = "Manage My Contractors";
    static final int MAX_ROWS = 2000;
    static final long PEOPLE_TIME_BUDGET_MS = 20000;
    static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(ContractorsResource.class.getName());

    /** Logs the full error for administrators and returns a readable message to the page. */
    private static Map<String,Object> failure(String what, Exception e) {
        LOG.log(java.util.logging.Level.SEVERE, DISPLAY + ": " + what + " failed", e);
        Map<String,Object> r = new LinkedHashMap<>();
        r.put("error", what + " failed: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " - " + e.getMessage()));
        return r;
    }

    @Override public String getPluginName() { return PLUGIN; }

    // ------------------------------------------------------------------ settings

    private String str(String name, String fallback) {
        String v;
        try { v = getSettingString(name); } catch (Throwable t) { return fallback; }
        return v == null || v.trim().isEmpty() ? fallback : v.trim();
    }
    private List<String> list(String name) {
        List<String> out = new ArrayList<>();
        String v;
        try { v = getSettingString(name); } catch (Throwable t) { v = null; }
        if (v != null) for (String p : v.split(",")) if (!p.trim().isEmpty()) out.add(p.trim());
        return out;
    }
    private int num(String name, int fallback) {
        try { int v = getSettingInt(name); return v > 0 ? v : fallback; } catch (Throwable e) { return fallback; }
    }
    private boolean flag(String name) {
        try { return getSettingBool(name); } catch (Throwable e) { return false; }
    }
    private String typeAttribute() { return str("identityTypeAttribute", "type"); }
    private String endAttribute() { return str("endDateAttribute", "endDate"); }
    private DateCodec codec() { return new DateCodec(str("endDateFormat", "MM/dd/yyyy"), str("timeZone", "UTC")); }
    private String mode() {
        String m = str("endDateUpdateMode", "identity").toLowerCase(Locale.ROOT);
        return m.equals("application") || m.equals("workflow") ? m : "identity";
    }
    private String provisioningWorkflow() { return str("provisioningWorkflow", "LCM Provisioning"); }

    /** Extension options such as "2 weeks=14d, 3 months=3m". */
    private List<Map<String,Object>> options() {
        List<Map<String,Object>> out = new ArrayList<>();
        for (String part : list("extensionOptions")) {
            String[] kv = part.split("=", 2);
            if (kv.length != 2) continue;
            String amount = kv[1].trim().toLowerCase(Locale.ROOT);
            if (!amount.matches("\\d+[dwm]")) continue;
            int n = Integer.parseInt(amount.substring(0, amount.length() - 1));
            char unit = amount.charAt(amount.length() - 1);
            Map<String,Object> o = new LinkedHashMap<>();
            o.put("label", kv[0].trim());
            o.put("days", unit == 'd' ? n : unit == 'w' ? n * 7 : 0);
            o.put("months", unit == 'm' ? n : 0);
            out.add(o);
        }
        return out;
    }

    /** Settings problems, shown on the page so administrators can fix them from the plugin card. */
    private List<String> setupProblems() throws GeneralException {
        List<String> p = new ArrayList<>(SelfCheck.problems(getClass(), "org.managemycontractors.iiq.ContractorsResource", "org.managemycontractors.iiq.ContractorsResource$Action", "org.managemycontractors.iiq.DateCodec"));
        try { DateCodec.validate(str("endDateFormat", "MM/dd/yyyy")); } catch (Exception e) { p.add("End date format is not a valid date pattern."); }
        String m = mode();
        if (m.equals("application")) {
            if (getSettingString("endDateApplication") == null || str("endDateApplication", "").isEmpty()) p.add("End date update mode is 'application' but no end date application is set.");
            else if (getContext().getObjectByName(Application.class, str("endDateApplication", "")) == null) p.add("End date application '" + str("endDateApplication", "") + "' was not found.");
            if (str("endDateApplicationAttribute", "").isEmpty()) p.add("End date update mode is 'application' but no application attribute is set.");
        }
        if (flag("syncToApplications")) {
            try { Class.forName("sailpoint.api.Identitizer"); } catch (Throwable e) { p.add("Sync to applications is on, but this IdentityIQ has no refresh API the plugin can use."); }
        }
        if (m.equals("workflow")) checkWorkflow(p, str("endDateWorkflow", ""), "End date workflow");
        if (flag("enableAccounts") || m.equals("application") || (flag("disableEnabled") && str("disableWorkflow", "").isEmpty())) {
            checkWorkflow(p, provisioningWorkflow(), "Provisioning workflow");
        }
        if (flag("disableEnabled") && !str("disableWorkflow", "").isEmpty()) checkWorkflow(p, str("disableWorkflow", ""), "Disable workflow");
        return p;
    }
    private void checkWorkflow(List<String> p, String name, String label) throws GeneralException {
        if (name.isEmpty()) p.add(label + " is not set.");
        else if (getContext().getObjectByName(Workflow.class, name) == null) p.add(label + " '" + name + "' was not found.");
    }

    // ------------------------------------------------------------------ ownership

    private Identity me() throws GeneralException {
        Identity me = getLoggedInUser();
        if (me == null || me.isWorkgroup()) throw new UnauthorizedAccessException("Sign in as a person to use " + DISPLAY + ".");
        return me;
    }

    private Filter ownerFilter(Identity me) {
        String o = str("ownership", "manager").toLowerCase(Locale.ROOT);
        Filter byManager = Filter.eq("manager.id", me.getId());
        Filter byAdmin = Filter.eq("administrator.id", me.getId());
        if (o.equals("administrator")) return byAdmin;
        if (o.equals("both")) return Filter.or(byManager, byAdmin);
        return byManager;
    }

    private boolean ownedBy(Identity person, Identity me) {
        String o = str("ownership", "manager").toLowerCase(Locale.ROOT);
        boolean viaManager = person.getManager() != null && me.getId().equals(person.getManager().getId());
        boolean viaAdmin = person.getAdministrator() != null && me.getId().equals(person.getAdministrator().getId());
        if (o.equals("administrator")) return viaAdmin;
        if (o.equals("both")) return viaManager || viaAdmin;
        return viaManager;
    }

    private boolean typeMatches(Identity person) {
        List<String> types = list("identityTypes");
        if (types.isEmpty()) return true;
        Object t = person.getAttribute(typeAttribute());
        if (t == null) return false;
        for (String allowed : types) if (allowed.equalsIgnoreCase(t.toString().trim())) return true;
        return false;
    }

    /** Loads a person and confirms the signed-in user may act on them. */
    private Identity owned(Identity me, Object id) throws GeneralException {
        if (!(id instanceof String) || !((String) id).matches("[A-Za-z0-9]{1,64}")) throw denied();
        Identity person = getContext().getObjectById(Identity.class, (String) id);
        if (person == null || person.isWorkgroup() || person.getId().equals(me.getId())) throw denied();
        if (!ownedBy(person, me) || !typeMatches(person)) throw denied();
        if (flag("activeOnly") && person.isInactive()) throw denied();
        return person;
    }

    private static UnauthorizedAccessException denied() {
        return new UnauthorizedAccessException("You can only manage people who report to you.");
    }

    // ------------------------------------------------------------------ reads

    @GET @Path("config") @AllowAll
    public Map<String,Object> config() {
        return guard("Loading settings", () -> configImpl());
    }

    private Map<String,Object> configImpl() throws GeneralException {
        Identity me = me();
        DateCodec codec = codec();
        Map<String,Object> r = new LinkedHashMap<>();
        r.put("requester", me.getDisplayableName());
        r.put("today", codec.today().toString());
        r.put("warnDays", num("warnDays", 30));
        r.put("maxDays", num("maxExtensionDays", 180));
        r.put("allowCustomDate", flag("allowCustomDate"));
        r.put("options", options());
        r.put("columns", columns());
        r.put("enableAccounts", flag("enableAccounts"));
        r.put("disableEnabled", flag("disableEnabled"));
        r.put("requireReason", flag("disableRequireReason"));
        r.put("endDateMode", mode());
        r.put("problems", setupProblems());
        return r;
    }

    private List<Map<String,String>> columns() {
        List<Map<String,String>> out = new ArrayList<>();
        for (String part : list("extraColumns")) {
            String[] kv = part.split(":", 2);
            Map<String,String> c = new LinkedHashMap<>();
            c.put("attribute", kv[0].trim());
            c.put("label", kv.length > 1 && !kv[1].trim().isEmpty() ? kv[1].trim() : kv[0].trim());
            out.add(c);
        }
        return out;
    }

    private static String attr(Identity i, String name) {
        Object v;
        switch (name) {
            case "email": v = i.getEmail(); break;
            case "name": v = i.getName(); break;
            case "displayName": v = i.getDisplayableName(); break;
            case "manager": v = i.getManager() == null ? null : i.getManager().getDisplayableName(); break;
            default: v = i.getAttribute(name);
        }
        return v == null ? "" : v.toString();
    }

    private Map<String,Object> row(Identity p, DateCodec codec) {
        Map<String,Object> r = new LinkedHashMap<>();
        r.put("id", p.getId());
        r.put("name", p.getName());
        r.put("displayName", p.getDisplayableName());
        r.put("type", attr(p, typeAttribute()));
        r.put("inactive", p.isInactive());
        Map<String,String> cols = new LinkedHashMap<>();
        for (Map<String,String> c : columns()) cols.put(c.get("attribute"), attr(p, c.get("attribute")));
        r.put("columns", cols);
        try {
            LocalDate end = codec.read(p.getAttribute(endAttribute()));
            r.put("endDate", end == null ? null : end.toString());
            r.put("daysLeft", end == null ? null : ChronoUnit.DAYS.between(codec.today(), end));
        } catch (IllegalArgumentException e) {
            r.put("endDate", null);
            r.put("daysLeft", null);
            r.put("endDateError", String.valueOf(p.getAttribute(endAttribute())));
        }
        return r;
    }

    @GET @Path("people") @AllowAll
    public Map<String,Object> people() {
        return guard("Loading people", () -> peopleImpl());
    }

    private Map<String,Object> peopleImpl() throws GeneralException {
        stage = "identifying you";
        return loadPeople(me());
    }

    private Map<String,Object> loadPeople(Identity me) throws GeneralException {
        stage = "reading the plugin settings";
        SailPointContext ctx = getContext();
        QueryOptions q = new QueryOptions();
        q.addFilter(ownerFilter(me));
        q.addFilter(Filter.ne("id", me.getId()));
        q.addFilter(Filter.or(Filter.isnull("workgroup"), Filter.eq("workgroup", false)));
        if (flag("activeOnly")) q.addFilter(Filter.or(Filter.isnull("inactive"), Filter.eq("inactive", false)));
        q.addOrdering("displayName", true).addOrdering("name", true);
        queryLimit(q, "setResultLimit", MAX_ROWS + 1);
        // Collect ids first, then load each identity, so very large teams never hold one long cursor.
        List<String> ids = new ArrayList<>();
        // Order columns are also selected: some databases reject ORDER BY on columns that are not selected.
        stage = "searching for the people you own";
        Iterator<Object[]> it = ctx.search(Identity.class, q, Arrays.asList("id", "displayName", "name"));
        try { while (it.hasNext()) ids.add((String) it.next()[0]); } finally { Util.flushIterator(it); }
        boolean truncated = ids.size() > MAX_ROWS;
        long deadline = System.currentTimeMillis() + PEOPLE_TIME_BUDGET_MS;
        if (truncated) ids = ids.subList(0, MAX_ROWS);
        DateCodec codec = codec();
        List<Map<String,Object>> rows = new ArrayList<>();
        int n = 0;
        boolean slow = false;
        for (String id : ids) {
            // Stop before a proxy or load balancer would cut the request off; the page says so.
            if (System.currentTimeMillis() > deadline) { slow = true; break; }
            stage = "loading identity " + id;
            Identity p = ctx.getObjectById(Identity.class, id);
            stage = "reading the type and end date of " + (p == null ? id : p.getName());
            if (p != null && typeMatches(p)) rows.add(row(p, codec));
            stage = "clearing the cache";
            if (++n % 100 == 0) ctx.decache();
        }
        stage = "preparing the answer";
        Map<String,Object> r = new LinkedHashMap<>();
        r.put("rows", rows);
        r.put("truncated", truncated || slow);
        r.put("checked", n);
        r.put("owned", ids.size());
        return r;
    }

    private boolean appAllowed(String app) {
        List<String> apps = list("enableApplications");
        if (apps.isEmpty()) return true;
        for (String a : apps) if (a.equalsIgnoreCase(app)) return true;
        return false;
    }

    @GET @Path("accounts") @AllowAll
    public Map<String,Object> accounts(@QueryParam("id") String id) {
        return guard("Loading accounts", () -> accountsImpl(id));
    }

    private Map<String,Object> accountsImpl(String id) throws GeneralException {
        stage = "loading the person and their accounts";
        Identity me = me();
        Identity p = owned(me, id);
        DateCodec codec = codec();
        Map<String,Object> r = row(p, codec);
        LocalDate end = r.get("endDate") == null ? null : LocalDate.parse((String) r.get("endDate"));
        boolean future = end != null && end.isAfter(codec.today());
        boolean can = flag("enableAccounts") && future;
        r.put("canEnable", can);
        r.put("enableBlockedReason", !flag("enableAccounts") ? "Re-enabling accounts is turned off." :
            future ? null : "Extend the end date into the future before re-enabling accounts.");
        List<Map<String,Object>> accounts = new ArrayList<>();
        List<Link> links = p.getLinks();
        if (links != null) for (Link l : links) {
            Map<String,Object> a = new LinkedHashMap<>();
            a.put("id", l.getId());
            a.put("application", l.getApplicationName());
            a.put("account", l.getDisplayableName() != null ? l.getDisplayableName() : l.getNativeIdentity());
            a.put("disabled", l.isDisabled());
            a.put("enableable", can && l.isDisabled() && appAllowed(l.getApplicationName()));
            accounts.add(a);
        }
        r.put("accounts", accounts);
        return r;
    }

    // ------------------------------------------------------------------ writes

    private static Map<String,Object> error(String message) {
        Map<String,Object> r = new LinkedHashMap<>();
        r.put("error", message);
        return r;
    }
    private static Map<String,Object> ok(String message) {
        Map<String,Object> r = new LinkedHashMap<>();
        r.put("message", message);
        return r;
    }

    private void audit(Identity me, Identity target, String action, String s1, String s2, String s3) throws GeneralException {
        AuditEvent ev = new AuditEvent();
        ev.setSource(me.getName());
        ev.setAction(DISPLAY + " - " + action);
        ev.setTarget(target.getName());
        ev.setApplication(DISPLAY);
        if (s1 != null) ev.setString1(s1);
        if (s2 != null) ev.setString2(s2);
        if (s3 != null) ev.setString3(s3);
        getContext().saveObject(ev);
        getContext().commitTransaction();
    }

    /** Launches a workflow by name and fails loudly when it cannot start. */
    private void launch(String workflowName, String caseName, Map<String,Object> vars) throws GeneralException {
        Workflow wf = getContext().getObjectByName(Workflow.class, workflowName);
        if (wf == null) throw new GeneralException("Workflow '" + workflowName + "' was not found. Check the plugin settings.");
        WorkflowLaunch result = new Workflower(getContext()).launchSafely(wf, caseName, vars);
        if (result == null || "failed".equalsIgnoreCase(String.valueOf(result.getStatus()))) {
            throw new GeneralException("Workflow '" + workflowName + "' could not be started. Check the IdentityIQ log.");
        }
    }

    /** Sends a plan through the out-of-the-box provisioning workflow so it is audited and tracked as a request. */
    private void provision(Identity me, Identity target, ProvisioningPlan plan, String what) throws GeneralException {
        plan.setIdentity(target);
        Map<String,Object> vars = new HashMap<>();
        vars.put("identityName", target.getName());
        vars.put("plan", plan);
        vars.put("launcher", me.getName());
        vars.put("source", "LCM");
        vars.put("flow", "AccountsRequest");
        vars.put("approvalScheme", str("approvalScheme", "none"));
        vars.put("notificationScheme", str("notificationScheme", "none"));
        launch(provisioningWorkflow(), DISPLAY + " - " + what + " for " + target.getName(), vars);
    }

    private static LocalDate parseIso(Object v) {
        if (!(v instanceof String)) return null;
        try { return LocalDate.parse((String) v); } catch (Exception e) { return null; }
    }

    @POST @Path("extend") @Consumes("application/json") @AllowAll
    public Map<String,Object> extend(Map<String,Object> body) {
        return guard("Extending the end date", () -> extendImpl(body));
    }

    private Map<String,Object> extendImpl(Map<String,Object> body) throws GeneralException {
        Identity me = me();
        if (body == null) return error("Nothing to save.");
        Identity p = owned(me, body.get("id"));
        DateCodec codec = codec();
        LocalDate today = codec.today();
        LocalDate chosen = parseIso(body.get("date"));
        if (chosen == null) return error("Choose a valid new end date.");
        if (!chosen.isAfter(today)) return error("The new end date must be after today.");
        int max = num("maxExtensionDays", 180);
        if (chosen.isAfter(today.plusDays(max))) return error("The new end date can be at most " + max + " days from today.");
        LocalDate current;
        try { current = codec.read(p.getAttribute(endAttribute())); } catch (IllegalArgumentException e) { current = null; }
        if (!flag("allowCustomDate")) {
            LocalDate base = current == null || current.isBefore(today) ? today : current;
            boolean match = false;
            for (Map<String,Object> o : options()) {
                LocalDate d = base.plusMonths((Integer) o.get("months")).plusDays((Integer) o.get("days"));
                if (d.equals(chosen)) match = true;
            }
            if (!match) return error("Choose one of the extension options.");
        }

        String m = mode();
        boolean updateIdentity = m.equals("identity") || flag("updateIdentityImmediately");
        if (m.equals("application")) {
            String app = str("endDateApplication", "");
            String appAttr = str("endDateApplicationAttribute", "");
            if (app.isEmpty() || appAttr.isEmpty()) return error("The end date application is not configured.");
            ProvisioningPlan plan = new ProvisioningPlan();
            int count = 0;
            List<Link> links = p.getLinks();
            if (links != null) for (Link l : links) {
                if (!app.equalsIgnoreCase(l.getApplicationName())) continue;
                AccountRequest ar = new AccountRequest(AccountRequest.Operation.Modify, l.getApplicationName(), l.getInstance(), l.getNativeIdentity());
                ar.add(new AttributeRequest(appAttr, ProvisioningPlan.Operation.Set, codec.write(chosen, str("endDateApplicationFormat", codec.format()))));
                plan.add(ar);
                count++;
            }
            if (count == 0) return error(p.getDisplayableName() + " has no account on " + app + ", so the end date cannot be sent there.");
            provision(me, p, plan, "Extend end date");
        } else if (m.equals("workflow")) {
            Map<String,Object> vars = new HashMap<>();
            vars.put("identityName", p.getName());
            vars.put("requester", me.getName());
            vars.put("endDate", chosen.toString());
            vars.put("endDateFormatted", String.valueOf(codec.write(chosen)));
            vars.put("previousEndDate", current == null ? null : current.toString());
            launch(str("endDateWorkflow", ""), DISPLAY + " - Extend end date for " + p.getName(), vars);
        }
        String synced = "";
        if (updateIdentity) {
            p.setAttribute(endAttribute(), codec.write(chosen));
            if (flag("markNeedsRefresh")) p.setNeedsRefresh(true);
            getContext().saveObject(p);
            getContext().commitTransaction();
            synced = afterIdentityUpdate(p);
        }
        audit(me, p, "Extend End Date", current == null ? "" : current.toString(), chosen.toString(), m);
        String where = m.equals("identity") ? "" : m.equals("application") ? " The change was sent to " + str("endDateApplication", "") + "." : " Your organisation's end date workflow was started.";
        return ok(p.getDisplayableName() + "'s end date is now " + chosen.format(java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)) + "." + where + synced);
    }

    @POST @Path("enable") @Consumes("application/json") @AllowAll
    public Map<String,Object> enable(Map<String,Object> body) {
        return guard("Re-enabling accounts", () -> enableImpl(body));
    }

    private Map<String,Object> enableImpl(Map<String,Object> body) throws GeneralException {
        Identity me = me();
        if (!flag("enableAccounts")) return error("Re-enabling accounts is turned off.");
        if (body == null || !(body.get("accounts") instanceof List) || ((List<?>) body.get("accounts")).isEmpty()) return error("Choose at least one account.");
        Identity p = owned(me, body.get("id"));
        DateCodec codec = codec();
        LocalDate end;
        try { end = codec.read(p.getAttribute(endAttribute())); } catch (IllegalArgumentException e) { end = null; }
        if (end == null || !end.isAfter(codec.today())) return error("Extend the end date into the future before re-enabling accounts.");
        Set<String> wanted = new HashSet<>();
        for (Object o : (List<?>) body.get("accounts")) wanted.add(String.valueOf(o));
        ProvisioningPlan plan = new ProvisioningPlan();
        List<String> names = new ArrayList<>();
        List<Link> links = p.getLinks();
        if (links != null) for (Link l : links) {
            if (!wanted.remove(l.getId())) continue;
            if (!l.isDisabled() || !appAllowed(l.getApplicationName())) return error("Account " + l.getApplicationName() + " can't be re-enabled here.");
            plan.add(new AccountRequest(AccountRequest.Operation.Enable, l.getApplicationName(), l.getInstance(), l.getNativeIdentity()));
            names.add(l.getApplicationName());
        }
        if (!wanted.isEmpty() || names.isEmpty()) return error("The account list changed. Reload and try again.");
        provision(me, p, plan, "Enable accounts");
        audit(me, p, "Enable Accounts", String.join(", ", names), end.toString(), null);
        return ok("Request submitted to re-enable " + names.size() + (names.size() == 1 ? " account" : " accounts") + " for " + p.getDisplayableName() + ". Track it in Access Requests.");
    }

    @POST @Path("disable") @Consumes("application/json") @AllowAll
    public Map<String,Object> disable(Map<String,Object> body) {
        return guard("Disabling", () -> disableImpl(body));
    }

    private Map<String,Object> disableImpl(Map<String,Object> body) throws GeneralException {
        Identity me = me();
        if (!flag("disableEnabled")) return error("Disabling is turned off.");
        if (body == null) return error("Nothing to save.");
        Identity p = owned(me, body.get("id"));
        String reason = body.get("reason") instanceof String ? ((String) body.get("reason")).trim() : "";
        if (reason.length() > 500) reason = reason.substring(0, 500);
        if (flag("disableRequireReason") && reason.isEmpty()) return error("Enter a reason.");
        DateCodec codec = codec();
        String workflow = str("disableWorkflow", "");
        if (!workflow.isEmpty()) {
            Map<String,Object> vars = new HashMap<>();
            vars.put("identityName", p.getName());
            vars.put("requester", me.getName());
            vars.put("reason", reason);
            vars.put("endDate", codec.today().toString());
            launch(workflow, DISPLAY + " - Disable " + p.getName(), vars);
        } else {
            ProvisioningPlan plan = new ProvisioningPlan();
            int count = 0;
            List<Link> links = p.getLinks();
            if (links != null) for (Link l : links) {
                if (l.isDisabled()) continue;
                plan.add(new AccountRequest(AccountRequest.Operation.Disable, l.getApplicationName(), l.getInstance(), l.getNativeIdentity()));
                count++;
            }
            if (count > 0) provision(me, p, plan, "Disable accounts");
        }
        String synced = "";
        if (flag("disableSetsEndDateToday")) {
            p.setAttribute(endAttribute(), codec.write(codec.today()));
            if (flag("markNeedsRefresh")) p.setNeedsRefresh(true);
            getContext().saveObject(p);
            getContext().commitTransaction();
            synced = afterIdentityUpdate(p);
        }
        audit(me, p, "Disable", reason, workflow.isEmpty() ? provisioningWorkflow() : workflow, null);
        return ok(p.getDisplayableName() + " is being disabled." + (workflow.isEmpty() ? " Track it in Access Requests." : "") + synced);
    }

    // ------------------------------------------------------------------ sync to applications

    /** Runs attribute sync when it is turned on; returns a sentence for the result message. */
    private String afterIdentityUpdate(Identity p) {
        if (!flag("syncToApplications")) return "";
        stage = "synchronizing " + p.getName() + " to applications";
        String err = synchronize(getContext(), p, flag("markNeedsRefresh"));
        return err == null ? " Applications with an end date target were updated."
                           : " The end date was saved, but syncing it to applications failed: " + err;
    }

    private Object identitizer;

    /**
     * Runs an Identity Refresh for one person with only "Synchronize attributes" on, so IdentityIQ pushes the
     * new end date to the targets configured on the end date identity attribute (Identity Mappings), for
     * example the source system or Active Directory. Attribute promotion stays off, otherwise the refresh
     * would read the old date back from the source. Called by reflection so the plugin still loads where the
     * refresh API differs; returns null or an error.
     */
    private String synchronize(SailPointContext ctx, Identity person, boolean markRefresh) {
        try {
            if (identitizer == null) {
                Class<?> type = Class.forName("sailpoint.api.Identitizer");
                @SuppressWarnings("unchecked")
                Map<String,Object> args = (Map<String,Object>) Class.forName("sailpoint.object.Attributes").getConstructor().newInstance();
                args.put("synchronizeAttributes", Boolean.TRUE);
                args.put("promoteAttributes", Boolean.FALSE);
                args.put("noManagerCorrelation", Boolean.TRUE);
                args.put("correlateEntitlements", Boolean.FALSE);
                args.put("provision", Boolean.FALSE);
                Object made = null;
                for (java.lang.reflect.Constructor<?> k : type.getConstructors()) {
                    Class<?>[] pt = k.getParameterTypes();
                    if (pt.length == 2 && pt[0].isInstance(ctx) && pt[1].isInstance(args)) { made = k.newInstance(ctx, args); break; }
                }
                if (made == null) return "this IdentityIQ version has no supported refresh API";
                try { type.getMethod("prepare").invoke(made); } catch (NoSuchMethodException ignored) { /* older versions */ }
                identitizer = made;
            }
            identitizer.getClass().getMethod("refresh", Identity.class).invoke(identitizer, person);
            ctx.commitTransaction();
            // The refresh clears needsRefresh; set it again so the regular refresh task still processes this person.
            if (markRefresh) {
                Identity again = ctx.getObjectById(Identity.class, person.getId());
                if (again != null) { again.setNeedsRefresh(true); ctx.saveObject(again); ctx.commitTransaction(); }
            }
            return null;
        } catch (Throwable e) {
            Throwable root = e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null ? e.getCause() : e;
            ERRLOG.log(java.util.logging.Level.SEVERE, getPluginName() + ": syncing " + person.getName() + " to applications failed", root);
            try { ((Object) ctx).getClass().getMethod("rollbackTransaction").invoke(ctx); } catch (Throwable ignored) { /* nothing to roll back */ }
            return root.getClass().getSimpleName() + (root.getMessage() == null ? "" : " - " + root.getMessage());
        }
    }

    // ------------------------------------------------------------------ error handling
    // IdentityIQ cannot write an error response for exceptions thrown from plugin REST methods (the request
    // fails with "ContentTypeList does not contain a supported content type" and the browser sees no reply).
    // Every endpoint therefore returns errors as ordinary JSON, and logs the full stack trace.

    private interface Action { Map<String,Object> run() throws Exception; }

    private Map<String,Object> guard(String what, Action action) {
        try {
            stage = "";
            Map<String,Object> r = action.run();
            @SuppressWarnings("unchecked")
            Map<String,Object> plain = (Map<String,Object>) plain(r == null ? new LinkedHashMap<String,Object>() : r);
            return plain;
        } catch (UnauthorizedAccessException e) {
            Map<String,Object> r = new LinkedHashMap<>();
            r.put("error", e.getMessage() == null ? "You are not allowed to do this." : e.getMessage());
            r.put("denied", true);
            return r;
        } catch (Throwable e) {
            // Throwable, not Exception: a missing IdentityIQ method (NoSuchMethodError) must also be reported, not lost.
            ERRLOG.log(java.util.logging.Level.SEVERE, getPluginName() + ": " + what + " failed at step: " + stage, e);
            Throwable root = e;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            Map<String,Object> r = new LinkedHashMap<>();
            r.put("error", what + " failed" + (stage.isEmpty() ? "" : " while " + stage) + ": " + e.getClass().getSimpleName()
                + (e.getMessage() == null ? "" : " - " + e.getMessage())
                + (root != e ? " (cause: " + root.getClass().getSimpleName() + (root.getMessage() == null ? "" : " - " + root.getMessage()) + ")" : ""));
            return r;
        }
    }
    /** What the request was doing, so an error can say where it happened. */
    private String stage = "";

    /** Only strings, booleans, Integers, lists and maps; null map entries are dropped. Keeps every JSON writer happy. */
    private static Object plain(Object v) {
        if (v instanceof Map) {
            Map<String,Object> out = new LinkedHashMap<>();
            for (Map.Entry<?,?> e : ((Map<?,?>) v).entrySet()) if (e.getValue() != null) out.put(String.valueOf(e.getKey()), plain(e.getValue()));
            return out;
        }
        if (v instanceof Collection) {
            List<Object> out = new ArrayList<>();
            for (Object o : (Collection<?>) v) out.add(plain(o));
            return out;
        }
        if (v instanceof Long && (Long) v >= Integer.MIN_VALUE && (Long) v <= Integer.MAX_VALUE) return ((Long) v).intValue();
        if (v == null || v instanceof String || v instanceof Boolean || v instanceof Integer) return v;
        if (v instanceof Number) return v.toString();
        return String.valueOf(v);
    }

    private static final java.util.logging.Logger ERRLOG = java.util.logging.Logger.getLogger("plugin.errors");

    private static Map<String,Object> wrapList(List<Map<String,Object>> items) {
        Map<String,Object> r = new LinkedHashMap<>();
        r.put("items", items);
        return r;
    }

    /**
     * QueryOptions.setResultLimit / setFirstRow return different types across IdentityIQ versions
     * (void in some, QueryOptions in others), so they are called by name to work with either.
     */
    private static void queryLimit(QueryOptions q, String method, int value) {
        try { QueryOptions.class.getMethod(method, int.class).invoke(q, value); }
        catch (Exception e) { throw new IllegalStateException("QueryOptions." + method + " is not available", e); }
    }
}
