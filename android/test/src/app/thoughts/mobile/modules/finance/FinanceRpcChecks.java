package app.thoughts.mobile.modules.finance;

import app.thoughts.mobile.core.connection.ConnectionFailure;
import app.thoughts.mobile.core.connection.DeviceAccess;
import app.thoughts.mobile.core.connection.ServerApi;
import app.thoughts.mobile.core.connection.ServerProfile;
import java.time.LocalDate;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/** Runs only against the isolated CI SSH fixture; no Gist or production connection. */
public final class FinanceRpcChecks {
  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  public static void run(ServerProfile profile) throws Exception {
    ServerApi api = new ServerApi(profile);
    JSONObject session = DeviceAccess.enableFinance(profile, null);
    check(
        session.getJSONArray("capabilities").toString().contains("finance.write"),
        "Finance enrollment must grant explicit writes");
    check(
        session.getJSONArray("capabilities").toString().contains("thoughts"),
        "Finance enrollment must preserve existing grants");
    JSONObject before = api.request("/finance", "GET", null);
    String source = UUID.randomUUID().toString(),
        first = UUID.randomUUID().toString(),
        second = UUID.randomUUID().toString();
    try {
      api.request(
          "/finance/sources/" + source,
          "PUT",
          new JSONObject()
              .put("revision", before.getLong("revision"))
              .put("name", "CI 财务 " + source.substring(0, 8))
              .put("kind", "custom")
              .put("brand", JSONObject.NULL));
      JSONObject row =
          new JSONObject()
              .put("sourceId", source)
              .put("assets", 0)
              .put("liabilities", 500)
              .put("checkedOn", JSONObject.NULL)
              .put(
                  "items",
                  new JSONArray()
                      .put(
                          new JSONObject().put("id", "one").put("name", "第一项").put("assets", 10001))
                      .put(
                          new JSONObject()
                              .put("id", "two")
                              .put("name", "第二项")
                              .put("assets", 23002)));
      JSONObject value =
          new JSONObject()
              .put("revision", api.request("/finance", "GET", null).getLong("revision"))
              .put("date", LocalDate.parse(FinanceModel.today()).minusDays(7).toString())
              .put("mode", "sources")
              .put("rows", new JSONArray().put(row))
              .put("note", "CI only");
      api.request("/finance/snapshots/" + first, "PUT", value);
      JSONObject persisted = api.request("/finance/snapshots/" + first, "GET", null);
      check(
          persisted.getLong("assets") == 33003 && persisted.getLong("liabilities") == 500,
          "SSH storage must sum exact cents once");
      value
          .put("revision", api.request("/finance", "GET", null).getLong("revision"))
          .put("date", LocalDate.parse(FinanceModel.today()).minusDays(6).toString());
      row.getJSONArray("items").getJSONObject(0).put("name", "新名称").put("assets", 12001);
      api.request("/finance/snapshots/" + second, "PUT", value);
      check(
          api.request("/finance/snapshots/" + first, "GET", null)
              .getJSONArray("rows")
              .getJSONObject(0)
              .getJSONArray("items")
              .getJSONObject(0)
              .getString("name")
              .equals("第一项"),
          "Current source edits must preserve old snapshot names");
      boolean rejected = false;
      try {
        api.request("/finance/snapshots/" + second, "PUT", value);
      } catch (ConnectionFailure conflict) {
        rejected = conflict.code == 409;
      }
      check(rejected, "Stale financial writes must be rejected");
    } finally {
      for (String id : new String[] {second, first})
        try {
          api.request(
              "/finance/snapshots/" + id,
              "DELETE",
              new JSONObject()
                  .put("revision", api.request("/finance", "GET", null).getLong("revision")));
        } catch (ConnectionFailure absent) {
          if (absent.code != 404) throw absent;
        }
      api.request(
          "/finance/sources/" + source,
          "DELETE",
          new JSONObject()
              .put("revision", api.request("/finance", "GET", null).getLong("revision")));
    }
  }
}
