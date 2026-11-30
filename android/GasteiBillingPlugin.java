package com.gastei.app;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.Base64;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/*
 * Compras do Gastei Premium pelo Google Play.
 * Produtos que precisam existir no Play Console:
 *   - assinatura "gastei_premium" com os planos básicos "mensal" e "anual"
 *   - produto único "gastei_vitalicio"
 *   - temas (produto único cada): gastei_tema_cyber, gastei_tema_natureza, gastei_tema_rosa,
 *     gastei_tema_retro, gastei_tema_ouro, gastei_tema_oceano, gastei_tema_galaxia,
 *     gastei_tema_vulcao, gastei_tema_doce, gastei_tema_cafe
 *   - pacote de 4 temas (produto único): gastei_temas_pacote4
 *
 * Segurança (v51):
 *   - Cada compra só vale se a assinatura digital do Google Play conferir com a chave pública
 *     do app (Play Console › Monetização › Configuração de monetização › Licenciamento).
 *     A chave entra no lugar de __PLAY_KEY__ na hora de gerar o APK (segredo GASTEI_PLAY_KEY).
 *   - O que a pessoa comprou fica guardado aqui no lado nativo, num arquivo fora do backup do
 *     Android (noBackupFilesDir). O app não confia mais no que está salvo no armazenamento da página.
 *   - O início do teste grátis fica preso à data em que o app foi instalado.
 */
@CapacitorPlugin(name = "GasteiBilling")
public class GasteiBillingPlugin extends Plugin implements PurchasesUpdatedListener {
  static final String SUB = "gastei_premium";
  static final String LIFE = "gastei_vitalicio";
  static final String[] THEMES = {"cyber", "natureza", "rosa", "retro", "ouro", "oceano", "galaxia", "vulcao", "doce", "cafe"};
  static final String PACK = "gastei_temas_pacote4";
  private BillingClient client;
  private PluginCall pendingBuy;
  private final Map<String, ProductDetails> details = new HashMap<>();
  static final String PLAY_KEY = "__PLAY_KEY__";
  static final String ENT_FILE = "gastei-ent.json";
  /* 30/11/2026 17:30 UTC: instalações a partir daqui não têm teste grátis local (v53) */
  static final long NO_LOCAL_TRIAL_FROM = 1796059800000L;

  private static String playKey() {
    return PLAY_KEY.startsWith("__") ? "" : PLAY_KEY.replaceAll("\\s", "");
  }

  /* Confere a assinatura do Google Play. Sem a chave configurada, não há como conferir. */
  private boolean signed(Purchase p) {
    String k = playKey();
    if (k.isEmpty()) return true;
    try {
      PublicKey pub = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.decode(k, Base64.DEFAULT)));
      Signature sig = Signature.getInstance("SHA1withRSA");
      sig.initVerify(pub);
      sig.update(p.getOriginalJson().getBytes(StandardCharsets.UTF_8));
      return sig.verify(Base64.decode(p.getSignature(), Base64.DEFAULT));
    } catch (Exception e) {
      return false;
    }
  }

  private boolean valid(Purchase p) {
    return p.getPurchaseState() == Purchase.PurchaseState.PURCHASED
        && getContext().getPackageName().equals(p.getPackageName())
        && signed(p);
  }

  private File entFile() {
    return new File(getContext().getNoBackupFilesDir(), ENT_FILE);
  }

  private synchronized JSONObject readEnt() {
    try {
      File f = entFile();
      if (!f.exists()) return null;
      byte[] b = new byte[(int) f.length()];
      FileInputStream in = new FileInputStream(f);
      int n = 0;
      while (n < b.length) {
        int r = in.read(b, n, b.length - n);
        if (r < 0) break;
        n += r;
      }
      in.close();
      return new JSONObject(new String(b, 0, n, StandardCharsets.UTF_8));
    } catch (Exception e) {
      return null;
    }
  }

  private synchronized void writeEnt(JSONObject o) {
    try {
      File f = entFile();
      File t = new File(f.getPath() + ".tmp");
      FileOutputStream out = new FileOutputStream(t);
      out.write(o.toString().getBytes(StandardCharsets.UTF_8));
      out.close();
      if (!t.renameTo(f)) {
        f.delete();
        t.renameTo(f);
      }
    } catch (Exception e) {}
  }

  private long installTime() {
    try {
      PackageInfo pi = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
      return pi.firstInstallTime;
    } catch (Exception e) {
      return 0;
    }
  }

  /* Atualiza o que foi comprado. authoritative = lista completa vinda do Google Play. */
  private synchronized JSONObject updateEnt(List<Purchase> valid, boolean authoritative) {
    JSONObject e = readEnt();
    if (e == null) e = new JSONObject();
    try {
      boolean sub = authoritative ? false : e.optBoolean("sub");
      boolean life = authoritative ? false : e.optBoolean("life");
      boolean pack = authoritative ? false : e.optBoolean("pack");
      JSONArray old = e.optJSONArray("skins");
      List<String> skins = new ArrayList<>();
      if (!authoritative && old != null) for (int i = 0; i < old.length(); i++) skins.add(old.optString(i));
      for (Purchase p : valid) {
        for (String id : p.getProducts()) {
          if (SUB.equals(id)) sub = true;
          else if (LIFE.equals(id)) life = true;
          else if (PACK.equals(id)) pack = true;
          else if (id.startsWith("gastei_tema_")) {
            String k = id.substring("gastei_tema_".length());
            if (!skins.contains(k)) skins.add(k);
          }
        }
      }
      e.put("sub", sub);
      e.put("life", life);
      e.put("pack", pack);
      e.put("skins", new JSONArray(skins));
      if (authoritative || !valid.isEmpty()) e.put("at", System.currentTimeMillis());
      writeEnt(e);
    } catch (Exception x) {}
    return e;
  }

  private JSObject entOut(JSONObject e) {
    JSObject o = new JSObject();
    if (e == null) e = new JSONObject();
    o.put("sub", e.optBoolean("sub"));
    o.put("life", e.optBoolean("life"));
    o.put("pack", e.optBoolean("pack"));
    JSArray sk = new JSArray();
    JSONArray a = e.optJSONArray("skins");
    if (a != null) for (int i = 0; i < a.length(); i++) sk.put(a.optString(i));
    o.put("skins", sk);
    o.put("at", e.optLong("at", 0));
    o.put("trial", e.optLong("trial", 0));
    o.put("clk", e.optLong("clk", 0));
    o.put("signed", !playKey().isEmpty());
    JSONObject l = e.optJSONObject("legacy");
    JSObject lo = new JSObject();
    if (l != null) {
      lo.put("code", l.optString("code", ""));
      lo.put("pack", l.optInt("pack", 0));
      JSArray ls = new JSArray();
      JSONArray la = l.optJSONArray("skins");
      if (la != null) for (int i = 0; i < la.length(); i++) ls.put(la.optString(i));
      lo.put("skins", ls);
    }
    o.put("legacy", lo);
    return o;
  }

  /* Estado confiável: compras conferidas, início do teste e o maior horário já visto (contra relógio voltado). */
  @PluginMethod
  public void state(final PluginCall call) {
    JSONObject e;
    synchronized (this) {
      e = readEnt();
      boolean first = e == null;
      if (first) e = new JSONObject();
      try {
        long now = System.currentTimeMillis();
        long inst = installTime();
        long js = call.getData().optLong("trial", 0);
        long tr = e.optLong("trial", 0);
        long t = Long.MAX_VALUE;
        if (tr > 0) t = Math.min(t, tr);
        if (inst > 0) t = Math.min(t, inst);
        if (js > 0) t = Math.min(t, js);
        if (t == Long.MAX_VALUE || t > now) t = now;
        /* v53: o teste grátis local só vale para quem instalou antes da v53. Instalação nova (ou reinstalação)
           não ganha teste local: o teste de 7 dias passa a ser o da assinatura do Google Play (um por conta). */
        boolean old = inst > 0 ? inst < NO_LOCAL_TRIAL_FROM : (tr > 0 && tr < NO_LOCAL_TRIAL_FROM);
        if (!old) t = 0;
        e.put("trial", t);
        e.put("clk", Math.max(e.optLong("clk", 0), now));
        if (!e.has("legacy")) {
          /* primeira vez nesta versão: guarda o que a pessoa já tinha ativado por código antes */
          JSONObject l = new JSONObject();
          /* v54: só quem instalou antes da v53 pode trazer códigos antigos; instalação nova não aceita nada vindo da página */
          JSObject in = old ? call.getObject("legacy", new JSObject()) : new JSObject();
          l.put("code", in.optString("code", ""));
          l.put("pack", in.optInt("pack", 0));
          JSONArray s = in.optJSONArray("skins");
          l.put("skins", s == null ? new JSONArray() : s);
          e.put("legacy", l);
        }
        writeEnt(e);
      } catch (Exception x) {}
    }
    call.resolve(entOut(e));
  }

  @Override
  public void load() {
    client = BillingClient.newBuilder(getContext())
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .build();
  }

  private void ready(final PluginCall call, final Runnable ok) {
    if (client.isReady()) {
      ok.run();
      return;
    }
    client.startConnection(new BillingClientStateListener() {
      @Override
      public void onBillingSetupFinished(BillingResult r) {
        if (r.getResponseCode() == BillingClient.BillingResponseCode.OK) ok.run();
        else call.reject("indisponivel", String.valueOf(r.getResponseCode()));
      }

      @Override
      public void onBillingServiceDisconnected() {}
    });
  }

  private QueryProductDetailsParams params(String id, String type) {
    List<QueryProductDetailsParams.Product> list = new ArrayList<>();
    list.add(QueryProductDetailsParams.Product.newBuilder().setProductId(id).setProductType(type).build());
    return QueryProductDetailsParams.newBuilder().setProductList(list).build();
  }

  private QueryProductDetailsParams inappParams() {
    List<QueryProductDetailsParams.Product> list = new ArrayList<>();
    list.add(QueryProductDetailsParams.Product.newBuilder().setProductId(LIFE).setProductType(BillingClient.ProductType.INAPP).build());
    list.add(QueryProductDetailsParams.Product.newBuilder().setProductId(PACK).setProductType(BillingClient.ProductType.INAPP).build());
    for (String t : THEMES) {
      list.add(QueryProductDetailsParams.Product.newBuilder().setProductId("gastei_tema_" + t).setProductType(BillingClient.ProductType.INAPP).build());
    }
    return QueryProductDetailsParams.newBuilder().setProductList(list).build();
  }

  @PluginMethod
  public void products(final PluginCall call) {
    ready(call, () -> client.queryProductDetailsAsync(params(SUB, BillingClient.ProductType.SUBS), (r1, res1) -> {
      final List<ProductDetails> subs = res1.getProductDetailsList();
      client.queryProductDetailsAsync(inappParams(), (r2, res2) -> {
        JSArray plans = new JSArray();
        for (ProductDetails pd : subs) {
          details.put(pd.getProductId(), pd);
          List<ProductDetails.SubscriptionOfferDetails> offers = pd.getSubscriptionOfferDetails();
          if (offers == null) continue;
          for (ProductDetails.SubscriptionOfferDetails o : offers) {
            List<ProductDetails.PricingPhase> ph = o.getPricingPhases().getPricingPhaseList();
            if (ph.isEmpty()) continue;
            JSObject p = new JSObject();
            p.put("id", pd.getProductId());
            p.put("plan", o.getBasePlanId());
            p.put("offer", o.getOfferId());
            p.put("token", o.getOfferToken());
            p.put("price", ph.get(ph.size() - 1).getFormattedPrice());
            p.put("trial", ph.size() > 1 && ph.get(0).getPriceAmountMicros() == 0);
            plans.put(p);
          }
        }
        for (ProductDetails pd : res2.getProductDetailsList()) {
          details.put(pd.getProductId(), pd);
          ProductDetails.OneTimePurchaseOfferDetails o = pd.getOneTimePurchaseOfferDetails();
          if (o == null) continue;
          JSObject p = new JSObject();
          p.put("id", pd.getProductId());
          p.put("plan", LIFE.equals(pd.getProductId()) ? "vitalicio" : "tema");
          p.put("token", "");
          p.put("price", o.getFormattedPrice());
          plans.put(p);
        }
        JSObject out = new JSObject();
        out.put("plans", plans);
        call.resolve(out);
      });
    }));
  }

  @PluginMethod
  public void buy(final PluginCall call) {
    final String id = call.getString("id", "");
    final String token = call.getString("token", "");
    ready(call, () -> {
      ProductDetails pd = details.get(id);
      if (pd == null) {
        call.reject("produto");
        return;
      }
      BillingFlowParams.ProductDetailsParams.Builder b = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(pd);
      if (token != null && !token.isEmpty()) b.setOfferToken(token);
      final BillingFlowParams flow = BillingFlowParams.newBuilder()
          .setProductDetailsParamsList(Collections.singletonList(b.build()))
          .build();
      pendingBuy = call;
      getActivity().runOnUiThread(() -> {
        BillingResult r = client.launchBillingFlow(getActivity(), flow);
        if (r.getResponseCode() != BillingClient.BillingResponseCode.OK && pendingBuy == call) {
          pendingBuy = null;
          call.reject("falhou", String.valueOf(r.getResponseCode()));
        }
      });
    });
  }

  @Override
  public void onPurchasesUpdated(BillingResult r, List<Purchase> list) {
    PluginCall c = pendingBuy;
    pendingBuy = null;
    if (r.getResponseCode() == BillingClient.BillingResponseCode.OK && list != null) {
      List<Purchase> ok = new ArrayList<>();
      JSArray a = handle(list, ok);
      JSONObject e = updateEnt(ok, false);
      if (c != null) {
        JSObject o = new JSObject();
        o.put("purchases", a);
        o.put("ent", entOut(e));
        c.resolve(o);
      }
    } else if (c != null) {
      if (r.getResponseCode() == BillingClient.BillingResponseCode.USER_CANCELED) c.reject("cancelado", "cancel");
      else c.reject("falhou", String.valueOf(r.getResponseCode()));
    }
  }

  /* Só devolve compras válidas (pagas, deste app e com assinatura do Google conferida). */
  private JSArray handle(List<Purchase> list, List<Purchase> ok) {
    JSArray a = new JSArray();
    for (Purchase p : list) {
      if (!valid(p)) continue;
      ok.add(p);
      JSObject o = new JSObject();
      JSArray ids = new JSArray();
      for (String id : p.getProducts()) ids.put(id);
      o.put("products", ids);
      o.put("state", p.getPurchaseState());
      o.put("time", p.getPurchaseTime());
      a.put(o);
      if (p.getPurchaseState() == Purchase.PurchaseState.PURCHASED && !p.isAcknowledged()) {
        client.acknowledgePurchase(
            AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.getPurchaseToken()).build(),
            br -> {});
      }
    }
    return a;
  }

  @PluginMethod
  public void source(final PluginCall call) {
    String s = null;
    try {
      String pkg = getContext().getPackageName();
      if (Build.VERSION.SDK_INT >= 30) s = getContext().getPackageManager().getInstallSourceInfo(pkg).getInstallingPackageName();
      else s = getContext().getPackageManager().getInstallerPackageName(pkg);
    } catch (Exception e) {
      s = null;
    }
    JSObject o = new JSObject();
    o.put("installer", s == null ? "" : s);
    call.resolve(o);
  }

  @PluginMethod
  public void restore(final PluginCall call) {
    ready(call, () -> client.queryPurchasesAsync(
        QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build(),
        (r1, l1) -> client.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
            (r2, l2) -> {
              List<Purchase> all = new ArrayList<>(l1);
              all.addAll(l2);
              boolean auth = r1.getResponseCode() == BillingClient.BillingResponseCode.OK
                  && r2.getResponseCode() == BillingClient.BillingResponseCode.OK;
              List<Purchase> ok = new ArrayList<>();
              JSObject o = new JSObject();
              o.put("ok", auth);
              o.put("purchases", handle(all, ok));
              o.put("ent", entOut(auth ? updateEnt(ok, true) : readEnt()));
              call.resolve(o);
            })));
  }
}
