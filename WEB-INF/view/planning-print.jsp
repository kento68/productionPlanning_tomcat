<%@ page contentType="text/html; charset=UTF-8" pageEncoding="UTF-8" import="java.util.*,java.time.*,java.time.format.*,java.math.*,servlet.PlanningPrintServlet.PrintPlan,util.Inputs,util.FactoryConfig" %>
<%! private String h(Object value) { return Inputs.html(value); }
    private String color(String value, String fallback) {
        return value != null && value.matches("#[0-9A-Fa-f]{6}") ? value : fallback;
    }
    // DECIMAL列の保存精度は維持し、帳票上の不要な小数点以下のゼロだけ省く。
    private String numberText(String value) {
        if (value == null || value.isBlank()) return "";
        try { return new BigDecimal(value).stripTrailingZeros().toPlainString(); }
        catch (NumberFormatException ex) { return value; }
    }
    // 印刷の納期は保存済みDATEを変えず、YYYY/M/Dの表示だけ統一する。
    private String dueText(String value) {
        if (value == null || value.isBlank()) return "";
        try { return LocalDate.parse(value).format(DateTimeFormatter.ofPattern("yyyy/M/d")); }
        catch (DateTimeException ex) { return value; }
    }
    // 手配No.完全一致で紐づいた実績だけを使う。未照合や重複番号の残数は推測しない。
    private BigDecimal good(Map<String,String> progress) {
        if(progress==null||!"1".equals(progress.get("comparison_enabled"))||
                !"1".equals(progress.get("order_plan_count"))||
                "0".equals(progress.get("linked_count")))return null;
        try{return new BigDecimal(progress.get("good_qty"));}
        catch(RuntimeException ex){return null;}
    }
    // 必要残数の基準値は計画自身から取得する。日報の照合が未成立なら実績を0として表示する。
    private String remaining(PrintPlan plan,Map<String,String> progress) {
        BigDecimal produced=good(progress);
        try{return new BigDecimal(plan.get("required_quantity")).subtract(produced==null?BigDecimal.ZERO:produced).max(BigDecimal.ZERO).stripTrailingZeros().toPlainString();}
        catch(RuntimeException ex){return "";}
    }
    private String percent(Map<String,String> progress) {
        BigDecimal produced=good(progress);
        if(produced==null)return "";
        try{return produced.multiply(new BigDecimal("100")).divide(new BigDecimal(progress.get("required_quantity")),1,RoundingMode.HALF_UP).toPlainString()+"%";}
        catch(RuntimeException ex){return "";}
    }
    // Excel画面の列選択を印刷でも同じ順序・値で使用する。
    private String excelLabel(String id) {
        String[] ids={"no","remarks","order_quantity","due_date","machine_code","display_name",
                "cycle_seconds","cavities","remaining","hours","status","start_date","end_date",
                "start_time","end_time","order_no","progress","actual","worker","group_id","lr",
                "shots","remaining_shots","remaining_hours"};
        String[] labels={"No.","備考","手配個数","納期","機械No.","品番・品名","ｻｲｸﾙ",
                "取り数","必要残数","工数(H)","状態","開始日","完了日","開始時間",
                "終了時間","手配番号","達成率","生産実績数","作業者","ｸﾞﾙｰﾌﾟ名",
                "L/R区分","必要ｼｮｯﾄ数","残り必要ｼｮｯﾄ数","残り成形工数(H)"};
        for(int i=0;i<ids.length;i++)if(ids[i].equals(id))return labels[i];
        return id;
    }
    private String shots(String quantity,String cavities) {
        try {BigDecimal take=new BigDecimal(cavities);return take.signum()>0?
                new BigDecimal(quantity).divide(take,0,RoundingMode.CEILING).toPlainString():"";}
        catch(RuntimeException ex){return "";}
    }
    private String excelText(PrintPlan plan,String id,int number,Map<String,String> progress,
            Map<String,String> group,Map<String,String> workers,List<String> sides) {
        if("no".equals(id))return Integer.toString(number);
        if("due_date".equals(id)||"start_date".equals(id))return dueText(plan.get(id));
        if("end_date".equals(id))return dueText(plan.get("manual_end_date").isBlank()?plan.get("calculated_end_date"):plan.get("manual_end_date"));
        if("start_time".equals(id))return plan.get("start_time").replaceAll(":00$","");
        if("end_time".equals(id))return (plan.get("manual_end_time").isBlank()?plan.get("calculated_end_time"):plan.get("manual_end_time")).replaceAll(":00$","");
        if("hours".equals(id))return numberText(plan.get("manual_hours").isBlank()?plan.get("calculated_hours"):plan.get("manual_hours"));
        if("order_quantity".equals(id)||"cycle_seconds".equals(id)||"cavities".equals(id))return numberText(plan.get(id));
        if("remaining".equals(id))return remaining(plan,progress);
        if("progress".equals(id))return percent(progress);
        if("actual".equals(id))return numberText(good(progress)==null?"":good(progress).toPlainString());
        if("worker".equals(id))return workers.getOrDefault(plan.get("id"),"");
        if("group_id".equals(id))return group.getOrDefault("group_name","");
        if("lr".equals(id))return sides.size()>1?"L/R":sides.isEmpty()?"":sides.get(0).substring(0,1);
        if("shots".equals(id))return shots(plan.get("required_quantity"),plan.get("cavities"));
        if("remaining_shots".equals(id))return good(progress)==null?"":shots(remaining(plan,progress),plan.get("cavities"));
        if("remaining_hours".equals(id))
            try{if(good(progress)==null)return "";return numberText(new BigDecimal(shots(remaining(plan,progress),plan.get("cavities")))
                    .multiply(new BigDecimal(plan.get("cycle_seconds")))
                    .divide(new BigDecimal("3600"),2,RoundingMode.HALF_UP).toPlainString());}
            catch(RuntimeException ex){return "";}
        return plan.get(id);
    }
%>
<%-- 工場別Contextからのみ参照する印刷専用画面。通常画面の折りたたみ状態は変更しない。 --%>
<%
    LocalDate from=(LocalDate)request.getAttribute("printFrom");
    int days=(Integer)request.getAttribute("printDays");
    boolean allPeriod=Boolean.TRUE.equals(request.getAttribute("printAllPeriod"));
    String layout=(String)request.getAttribute("printLayout");
    String paper=(String)request.getAttribute("printPaper");
    String view=(String)request.getAttribute("printView");
    String colorMode=(String)request.getAttribute("printColorMode");
    Set<String> shown=(Set<String>)request.getAttribute("printFields");
    String expand=(String)request.getAttribute("printExpand");
    String machine=(String)request.getAttribute("printMachine");
    String search=(String)request.getAttribute("printSearch");
    List<PrintPlan> all=(List<PrintPlan>)request.getAttribute("printRows");
    Map<String,List<String>> assignments=(Map<String,List<String>>)request.getAttribute("printAssignments");
    Map<String,List<String>> lrSides=(Map<String,List<String>>)request.getAttribute("printLrSides");
    Map<String,Map<String,String>> groups=(Map<String,Map<String,String>>)request.getAttribute("printGroups");
    Map<String,Map<String,String>> progress=(Map<String,Map<String,String>>)request.getAttribute("printProgress");
    List<String> excelColumns=(List<String>)request.getAttribute("printExcelColumns");
    Map<String,Integer> excelWidths=(Map<String,Integer>)request.getAttribute("printExcelWidths");
    Map<String,String> workerNames=(Map<String,String>)request.getAttribute("printWorkerNames");
    Set<LocalDate> holidays=(Set<LocalDate>)request.getAttribute("printHolidays");
    int span="week".equals(layout)?7:1;
    int capacity="A4".equals(paper)?10:("week".equals(layout)?14:18);
    LocalDateTime printed=LocalDateTime.now(ZoneId.of("Asia/Tokyo"));
    String label="daily".equals(view)?"作業表":"excel".equals(view)?"Excel形式表示":"工程表";
    int pageCount=0;
    for(int step=0;!"excel".equals(view)&&step<days;step+=span){
        LocalDate a=from.plusDays(step),b=from.plusDays(Math.min(days,step+span));
        int count=0;
        for(PrintPlan plan:all)for(LocalDate day=a;day.isBefore(b);day=day.plusDays(1))if(plan.overlaps(day)){count++;break;}
        pageCount+=Math.max(1,(count+capacity-1)/capacity);
    }
    int pageNumber=0;
%>
<!doctype html><html lang="ja"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title><%=h(FactoryConfig.label())%> <%=h(label)%> 印刷ﾌﾟﾚﾋﾞｭｰ</title>
<link rel="stylesheet" href="<%=request.getContextPath()%>/css/planning-print.css?v=20261211-machine01">
<style>@page{size:<%=paper%> landscape;margin:8mm}</style></head>
<body class="print-view print-<%=layout%> print-<%=paper.toLowerCase(Locale.ROOT)%> <%= "mono".equals(colorMode)?"print-mono":"" %>">
<div class="print-controls"><strong><%=h(label)%> 印刷ﾌﾟﾚﾋﾞｭｰ</strong><span><%="current".equals(expand)?"画面上で見えていた工程のみ表示します。":"全工程・備考を表示します。"%></span>
<button type="button" onclick="window.print()">印刷・PDF保存</button><button type="button" onclick="window.close()">閉じる</button></div>
<% if(!"excel".equals(view)&&all.size()>capacity){ %><p class="print-warning">対象の計画が多いため、読みやすい文字ｻｲｽﾞを保つために複数ﾍﾟｰｼﾞへ分割します。</p><% } %>
<% if("excel".equals(view)){
   // Excel形式は20行固定で改ﾍﾟｰｼﾞしない。行高・用紙に応じたﾌﾞﾗｳｻﾞｰの改ﾍﾟｰｼﾞで1枚目の空白を抑える。
   List<PrintPlan> rows=all; %>
<section class="print-page print-excel-page">
<header class="print-heading"><div><h1><%=h(FactoryConfig.label())%>　Excel形式表示</h1><p>対象：<%=allPeriod?"全期間":h(from)+" ～ "+h(from.plusDays(days-1))%> ／ <%=all.size()%>計画</p></div>
<div class="print-meta">印刷：<%=printed.format(DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm"))%></div></header>
<table class="print-table print-excel-table"><thead><tr>
<% int totalWidth=0;for(String column:excelColumns)totalWidth+=excelWidths.getOrDefault(column,100);
   for(String column:excelColumns){ %><th style="width:<%=String.format(Locale.ROOT,"%.3f",excelWidths.getOrDefault(column,100)*100.0/totalWidth)%>%"><%=h(excelLabel(column))%></th><% } %>
</tr></thead><tbody>
<% if(rows.isEmpty()){ %><tr><td colspan="<%=excelColumns.size()%>" class="print-empty">対象期間の計画はありません。</td></tr><% } %>
<% for(int n=0;n<rows.size();n++){PrintPlan plan=rows.get(n);
   // 設備が切り替わる行だけ罫線を強調する。自動改ﾍﾟｰｼﾞでも行の順序を維持する。
   boolean machineStart=n>0&&!Objects.equals(plan.get("machine_code"),rows.get(n-1).get("machine_code")); %><tr<%=machineStart?" class=\"print-excel-machine-start\"":""%>>
<% for(String column:excelColumns){ %><td><%=h(excelText(plan,column,n+1,
      progress.get(plan.get("id")),groups.getOrDefault(plan.get("group_id"),Map.of()),workerNames,
      lrSides.getOrDefault(plan.get("id"),List.of())))%></td><% } %>
</tr><% } %></tbody></table>
<footer class="print-footer">必要残数は計画の必要個数から手配No.完全一致で照合した良品数を差し引きます。未照合は実績0として表示します。</footer>
</section><% }else{ %>
<% for(int step=0;step<days;step+=span){
    LocalDate first=from.plusDays(step),last=from.plusDays(Math.min(days,step+span));
    List<PrintPlan> inRange=new ArrayList<>();
    for(PrintPlan plan:all){for(LocalDate day=first;day.isBefore(last);day=day.plusDays(1))if(plan.overlaps(day)){inRange.add(plan);break;}}
    if("group".equals(expand))inRange.sort(Comparator.comparing((PrintPlan p)->p.get("group_id").isBlank()?"~":p.get("group_id"))
        .thenComparing(PrintPlan::start).thenComparing(p->p.get("id")));
    int parts=Math.max(1,(inRange.size()+capacity-1)/capacity);
    for(int part=0;part<parts;part++){ pageNumber++;
        List<PrintPlan> rows=inRange.subList(part*capacity,Math.min(inRange.size(),(part+1)*capacity));
%>
<section class="print-page">
  <header class="print-heading"><div><h1><%=h(FactoryConfig.label())%>　<%=h(label)%></h1>
  <p>対象：<%=first%> 8:30 ～ <%=last%> 8:30
  <% if(!machine.isBlank()){ %> ／ 設備：<%=h(machine)%><% } %>
  <% if(!search.isBlank()){ %> ／ 検索：<%=h(search)%><% } %></p></div>
  <div class="print-meta">印刷：<%=printed.format(DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm"))%><br><%=pageNumber%> / <%=pageCount%> ﾍﾟｰｼﾞ</div></header>
  <table class="print-table"><thead><tr><th class="p-machine">設備</th><th class="p-name">品番・品名 / 作業</th><th class="p-state">状態・納期</th>
  <% for(LocalDate day=first;day.isBefore(last);day=day.plusDays(1)){ %><th class="p-time"><%=day.format(DateTimeFormatter.ofPattern("M/d"))%> <%=day.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT,Locale.JAPANESE)%><% if("week".equals(layout)){ %><small>8:30 → 翌8:30</small><% }else{ %><div class="p-hour-labels"><% for(int hour=0;hour<24;hour++){ %><span><%=day.atTime(8,30).plusHours(hour).format(DateTimeFormatter.ofPattern("H:mm"))%></span><% } %></div><% } %></th><% } %>
  </tr></thead><tbody>
  <% if(rows.isEmpty()){ %><tr><td colspan="<%=3+span%>" class="print-empty">対象期間の計画はありません。</td></tr><% } %>
  <% String lastGroup="";
     for(PrintPlan plan:rows){
      String groupId=plan.get("group_id");
      if("group".equals(expand)&&!groupId.isBlank()&&!groupId.equals(lastGroup)){
        Map<String,String> group=groups.getOrDefault(groupId,Map.of());
        LocalDateTime earliest=null,latest=null;
        for(PrintPlan member:inRange)if(groupId.equals(member.get("group_id"))){
          if(earliest==null||member.start().isBefore(earliest))earliest=member.start();
          if(latest==null||member.end().isAfter(latest))latest=member.end();
        }
        lastGroup=groupId;
  %><tr class="p-group-row" style="--group-left-color:<%=color(group.get("left_color"),"#d5e5eb")%>;--group-bar-color:<%=color(group.get("bar_color"),"#eff5f7")%>"><td colspan="<%=3+span%>">案件：<%=h(group.getOrDefault("group_name","#"+groupId))%>
      ／ <%=h(earliest)%> ～ <%=h(latest)%>
      <% if(shown.contains("due")&&group.get("due_date")!=null){ %> ／ 納期 <%=h(dueText(group.get("due_date")))%><% } %>
      <% if(shown.contains("remarks")&&group.get("remarks")!=null){ %> ／ 備考 <%=h(group.get("remarks"))%><% } %></td></tr><% }
      String leftColor=color(plan.get("left_color"),"#f0f5f7");
      // 保存済みbar_colorは時間軸の行背景だけへ適用し、計画ﾊﾞｰの印刷色は従来値を維持する。
      String rowColor=color(plan.get("bar_color"),"#ffffff");
      String due=plan.get("due_date");
      boolean late=false,dueInvalid=false;
      // 旧ﾃﾞｰﾀの納期形式が不正でも、印刷ﾌﾟﾚﾋﾞｭｰ全体は表示する。
      if(!due.isBlank())try{late=plan.end().toLocalDate().isAfter(LocalDate.parse(due));}
      catch(DateTimeException ex){dueInvalid=true;}
  %>
  <tr><td class="p-machine"><%=h(plan.get("machine_code"))%></td>
  <td class="p-name" style="--left-color:<%=leftColor%>"><strong><%=h(plan.get("display_name"))%></strong>
      <% if(shown.contains("order")&&lrSides.getOrDefault(plan.get("id"),List.of()).isEmpty()&&!plan.get("order_no").isBlank()){ %><small>手配No. <%=h(plan.get("order_no"))%></small><% } %>
      <% if(shown.contains("order"))for(String side:lrSides.getOrDefault(plan.get("id"),List.of())){ %><small class="p-lr-side"><%=h(side)%></small><% } %>
      <% if(shown.contains("quantity")&&!plan.get("required_quantity").isBlank()){ %><small>必要 <%=h(numberText(plan.get("required_quantity")))%></small><% } %>
      <% if(shown.contains("molding")&&!plan.get("cycle_seconds").isBlank()){ %><small>ｻｲｸﾙ <%=h(numberText(plan.get("cycle_seconds")))%>秒 ／ 取り数 <%=h(numberText(plan.get("cavities")))%></small><% } %>
      <% if(shown.contains("hours")){String hours=plan.get("manual_hours").isBlank()?plan.get("calculated_hours"):plan.get("manual_hours");if(!hours.isBlank()){ %><small>工数 <%=h(numberText(hours))%>H</small><% }} %>
      <% if(shown.contains("progress")&&!percent(progress.get(plan.get("id"))).isBlank()){ %><small>達成率 <%=h(percent(progress.get(plan.get("id"))))%></small><% } %>
      <% if(shown.contains("remarks")&&!plan.get("remarks").isBlank()){ %><span class="p-remarks">備考：<%=h(plan.get("remarks"))%></span><% } %></td>
  <td class="p-state"><%=shown.contains("status")?h(plan.get("status")):""%><small class="<%=(late||dueInvalid)?"is-late":""%>"><%=!shown.contains("due")||due.isBlank()?"":("納期 "+h(dueText(due))+(dueInvalid?" ⚠ 形式を確認":late?" ⚠":""))%></small></td>
  <% for(LocalDate day=first;day.isBefore(last);day=day.plusDays(1)){ %>
    <td class="p-time"><div class="p-track" style="--plan-track-color:<%=rowColor%>" aria-label="<%=h(plan.start())%> ～ <%=h(plan.end())%>">
      <% if(holidays.contains(day)){ %><span class="p-holiday-shade" style="left:0;width:64.5833%"></span><% } %>
      <% if(holidays.contains(day.plusDays(1))){ %><span class="p-holiday-shade" style="left:64.5833%;width:35.4167%"></span><% } %>
      <% if(plan.overlaps(day)){ %><span class="p-bar" style="left:<%=String.format(Locale.ROOT,"%.4f",plan.left(day))%>%;width:<%=String.format(Locale.ROOT,"%.4f",plan.width(day))%>%;background:#46899a"></span><% } %>
      <% if(shown.contains("now")){double nowOffset=java.time.Duration.between(day.atTime(8,30),printed).toMinutes()/1440.0*100;
         if(nowOffset>=0&&nowOffset<=100){ %><span class="p-now" style="left:<%=String.format(Locale.ROOT,"%.4f",nowOffset)%>%" title="現在時刻"></span><% }} %>
      <span class="p-midnight" title="0:00"></span></div>
      <% if("daily".equals(view)){
           List<String> assigned=assignments.getOrDefault(plan.get("id")+":"+day,List.of());
           List<String> selectedAssigned=new ArrayList<>();
           for(String entry:assigned)if(entry.startsWith("WORKER：")?shown.contains("worker"):shown.contains("notes"))selectedAssigned.add(entry);
           if(!selectedAssigned.isEmpty()){ %><small class="p-assignments"><%=h(String.join(" ／ ",selectedAssigned))%></small><% }
         } %></td>
  <% } %></tr>
  <% } %></tbody></table>
  <footer class="print-footer">時間軸は当日8:30から翌日8:30。破線は深夜0:00。計画日時・工数は変更していません。</footer>
</section>
<% } } } %>
</body></html>
