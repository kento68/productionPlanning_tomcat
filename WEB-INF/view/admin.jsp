<%@ page pageEncoding="UTF-8" import="util.AuditDisplay,service.PlanningNoticeSettings,service.FactoryCalendarPolicy" %>
<%@ include file="common.jspf" %>
<h1>管理設定</h1>
<p>現在の工場：<strong><%=h(factoryLabel)%></strong>。お知らせ設定はこの工場だけに適用されます。</p>

<%-- 管理機能を1画面にまとめ、必要な区分だけ展開できるようにする。 --%>
<details class="panel admin-setting-panel" id="notice-settings">
  <summary>お知らせ設定</summary>
  <p>従来のお知らせは初期状態で有効です。追加した任意のお知らせは初期状態で無効です。変更は次の読込から反映されます。</p>
  <%-- CSRFは共通ﾌｨﾙﾀで検証。チェックがない項目は無効として保存する。 --%>
  <form method="post" action="<%=ctx%>/Admin">
    <input type="hidden" name="csrf" value="<%=h(session.getAttribute("csrf"))%>">
    <input type="hidden" name="action" value="saveNotices">
    <% Map<String,Boolean> noticeSettings=(Map<String,Boolean>)request.getAttribute("noticeSettings");
       if(noticeSettings==null) noticeSettings=Map.of(); %>
    <%-- 全体設定の下に、通知画面と同じ重大・注意・確認の区分を表示する。 --%>
    <div class="admin-notice-options">
      <% for(PlanningNoticeSettings.Option option:PlanningNoticeSettings.options()) {
           if(!"all".equals(option.level())) continue; %>
        <label class="admin-notice-option admin-notice-all">
          <input type="checkbox" name="<%=h(option.key())%>" <%=Boolean.TRUE.equals(noticeSettings.getOrDefault(option.key(),PlanningNoticeSettings.defaultEnabled(option.key())))?"checked":""%>>
          <span><strong><%=h(option.label())%></strong><small><%=h(option.description())%></small></span>
        </label>
      <% } %>
    </div>
    <% String[] noticeLevels={"critical","warning","info"};
       String[] noticeTitles={"⛔ 重大","⚠ 注意","ℹ 確認"};
       for(int levelIndex=0;levelIndex<noticeLevels.length;levelIndex++) { %>
      <section class="admin-notice-level admin-notice-<%=noticeLevels[levelIndex]%>" aria-label="<%=noticeTitles[levelIndex]%>">
        <h2><%=noticeTitles[levelIndex]%></h2>
        <div class="admin-notice-options">
          <% for(PlanningNoticeSettings.Option option:PlanningNoticeSettings.options()) {
               if(!noticeLevels[levelIndex].equals(option.level())) continue; %>
            <label class="admin-notice-option">
              <input type="checkbox" name="<%=h(option.key())%>" <%=Boolean.TRUE.equals(noticeSettings.getOrDefault(option.key(),PlanningNoticeSettings.defaultEnabled(option.key())))?"checked":""%>>
              <span><strong><%=h(option.label())%></strong><small><%=h(option.description())%></small></span>
            </label>
          <% } %>
        </div>
      </section>
    <% } %>
    <div class="actions"><button class="primary" type="submit">お知らせ設定を保存</button></div>
  </form>
</details>

<%-- 曜日別標準と勤務帯は工場DBのapp_settingsに保存する。既存計画の日程は別の確認操作まで保持する。 --%>
<details class="panel admin-setting-panel" id="calendar-settings">
  <summary>標準休日・非稼働時間・勤務帯</summary>
  <% FactoryCalendarPolicy calendar=(FactoryCalendarPolicy)request.getAttribute("calendarPolicy");
     String[] weekNames={"月","火","水","木","金","土","日"};
     String[] priorityNames={"日別補正","計画別","設備別","工場標準"};
     String[] priorityKeys={"DAY","PLAN","MACHINE","FACTORY"}; %>
  <p>この工場の新しい計画に適用します。保存済み計画の日時は、この画面の設定保存では変更しません。</p>
  <form method="post" action="<%=ctx%>/Admin" id="factory-calendar-form">
    <input type="hidden" name="csrf" value="<%=h(session.getAttribute("csrf"))%>">
    <input type="hidden" name="action" value="saveFactoryCalendar">
    <%-- 工場の休日、勤務帯、非稼働時間、優先順位を同じ区切りで表示する。送信項目と適用範囲は従来どおり。 --%>
    <div class="calendar-setting-grid">
    <section class="calendar-setting-card">
    <h2>標準休日</h2>
    <div class="calendar-weekday-choice">
      <% for(int i=1;i<=7;i++){ %>
      <label><input type="checkbox" name="holiday<%=i%>" <%=calendar.weekdays().contains(i)?"checked":""%>><%=weekNames[i-1]%>曜日</label>
      <% } %>
    </div>
    <p class="calendar-setting-hint">祝日の自動休日は、祝日ﾃﾞｰﾀの連携先がないため無効です。会社指定休日は休日ｶﾚﾝﾀﾞｰで登録します。</p>
    </section>
    <section class="calendar-setting-card">
    <h2>標準勤務帯</h2>
    <div class="calendar-shift-inputs">
      <label>昼勤開始 <input type="time" name="dayStart" value="<%=h(calendar.value("shift.dayStart","08:30"))%>" required></label>
      <label>昼勤終了 <input type="time" name="dayEnd" value="<%=h(calendar.value("shift.dayEnd","17:30"))%>" required></label>
      <label>夜勤開始 <input type="time" name="nightStart" value="<%=h(calendar.value("shift.nightStart","19:30"))%>" required></label>
      <label>夜勤終了 <input type="time" name="nightEnd" value="<%=h(calendar.value("shift.nightEnd","04:30"))%>" required></label>
    </div>
    <p class="calendar-setting-hint">勤務帯を変更しても登録済みの停止日時は変わりません。</p>
    </section>
    <section class="calendar-setting-card">
    <h2>曜日別の標準非稼働時間</h2>
    <label class="calendar-enabled"><input type="checkbox" name="nonworkEnabled" <%=calendar.enabled()?"checked":""%>> 標準非稼働時間を有効にする</label>
    <p class="calendar-setting-hint">HH:mm-HH:mm、複数はｶﾝﾏ区切り。終了24:00・翌日跨ぎに対応。NONE＝非稼働なし、OFF＝この曜日の標準設定を無効。</p>
    <div class="calendar-weekly-rules">
      <% for(int i=1;i<=7;i++){ %>
      <label><span><%=weekNames[i-1]%>曜日</span><input name="nonwork<%=i%>" maxlength="220" value="<%=h(calendar.weekdayText(i))%>" required></label>
      <% } %>
    </div>
    <p id="calendar-week-total" role="status">週間時間を計算しています。</p>
    </section>
    <section class="calendar-setting-card">
    <h2>非稼働設定の優先順位</h2>
    <p class="calendar-setting-hint">左端のつまみを移動するか上下ﾎﾞﾀﾝで変更します。休日ｶﾚﾝﾀﾞｰと設備停止はこの順位に関係なく適用します。</p>
    <input type="hidden" name="priority" id="calendar-priority-value" value="<%=h(String.join(",",calendar.priority()))%>">
    <ol id="calendar-priority-list" class="calendar-priority-list">
      <% for(String key:calendar.priority()){
           int index=java.util.Arrays.asList(priorityKeys).indexOf(key); %>
      <li draggable="true" data-key="<%=h(key)%>"><span class="calendar-priority-handle" title="ﾄﾞﾗｯｸﾞして移動">⠿</span><strong><%=priorityNames[index]%></strong><button type="button" data-move="up" aria-label="上へ">↑</button><button type="button" data-move="down" aria-label="下へ">↓</button></li>
      <% } %>
    </ol>
    </section>
    </div>
    <div class="actions"><button type="submit" class="primary">工場ｶﾚﾝﾀﾞｰ設定を保存</button><button type="button" id="calendar-reset">標準値に戻す</button></div>
  </form>
</details>

<%-- 保存済み計画の日時は設定保存と分離し、差分・保護対象・設備重複を見てから確定する。 --%>
<details class="panel admin-setting-panel" id="calendar-replan">
  <summary>既存計画へのｶﾚﾝﾀﾞｰ適用</summary>
  <div id="calendar-replan-control" data-csrf="<%=h(session.getAttribute("csrf"))%>">
    <p>未着手・未固定の計画だけを対象にします。生産中、完了済み、実績・作業記録付き、手動日時の計画は保護します。</p>
    <label>対象日 <input id="calendar-replan-date" type="date"></label>
    <button type="button" id="calendar-replan-preview">影響を確認</button>
    <p>対象日を空欄にすると全期間を確認します。</p>
    <p id="calendar-replan-message" role="status" aria-live="polite"></p>
    <div id="calendar-replan-results"></div>
    <button type="button" id="calendar-replan-apply" class="primary" hidden>確認した変更を適用</button>
  </div>
</details>

<details class="panel admin-setting-panel" id="machine-order-settings">
  <summary>設備・機械番号の並び順設定</summary>
  <%-- 設備順は既存の工場別app_settingsとPlanning APIを利用する。設備ﾏｽﾀ自体は変更しない。 --%>
  <section class="admin-machine-order" id="admin-machine-order" data-csrf="<%=h(session.getAttribute("csrf"))%>">
    <p>左端のつまみをﾄﾞﾗｯｸﾞして並べ替え、この工場の標準順として保存します。</p>
    <div id="admin-machine-order-list" aria-live="polite">設備を取得しています。</div>
    <div class="actions"><button type="button" id="admin-machine-order-save" class="primary">並び順を保存</button><button type="button" id="admin-machine-order-reset">標準順に戻す</button></div>
    <p id="admin-machine-order-message" role="status"></p>
  </section>
</details>
<details class="panel admin-setting-panel" id="related-settings">
  <summary>関連設定</summary>
  <div class="admin-setting-links"><a href="<%=ctx%>/Settings">久しぶり生産の設定</a><a href="<%=ctx%>/Imports">取込履歴</a></div>
  <p>ﾕｰｻﾞｰの登録・権限変更は、既存の共通ﾕｰｻﾞｰ管理画面で行ってください。</p>
</details>
<details class="panel admin-setting-panel" id="audit-log">
  <summary>監査ﾛｸﾞ（最新200件）</summary>
  <p>操作日時・担当者・対象と変更内容の要約を新しい順に表示します。</p>
  <%-- 記録済みの値は変更せず、表示名だけ日本語へ変換する。 --%>
  <div class="table-scroll"><table>
    <thead><tr><th>日時</th><th>担当者</th><th>対象</th><th>対象ID</th><th>操作</th><th>記録内容</th></tr></thead>
    <tbody>
    <% List<Map<String,String>> logs=(List<Map<String,String>>)request.getAttribute("logs");
       Map<String,String> actorNames=(Map<String,String>)request.getAttribute("actorNames");
       if(actorNames==null) actorNames=Map.of();
       if(logs!=null) for(Map<String,String> log:logs) {
         String actor=Objects.toString(log.get("actor"),""); %>
      <tr>
        <td><%=h(log.get("created_at"))%></td>
        <td title="担当者ID: <%=h(actor)%>"><%=h(actorNames.getOrDefault(actor,actor))%></td>
        <td><%=h(AuditDisplay.target(log.get("entity_name")))%></td>
        <td><%=h(log.get("entity_id"))%></td>
        <td><%=h(AuditDisplay.action(log.get("action")))%></td>
        <td><%=h(AuditDisplay.summary(log))%></td>
      </tr>
    <% } if(logs==null||logs.isEmpty()) { %>
      <tr><td colspan="6">監査記録はありません。</td></tr>
    <% } %>
    </tbody>
  </table></div>
</details>

<script defer src="<%=ctx%>/js/admin-machine-order.js?v=20261203-order01"></script>
<script defer src="<%=ctx%>/js/admin-calendar.js?v=20261207-01"></script>
<script defer src="<%=ctx%>/js/calendar-replan.js?v=20261207-01"></script>
<%@ include file="/footer.jsp" %>
