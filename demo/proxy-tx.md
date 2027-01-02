---
layout: default
title: 事务判官：这一次调用，到底走没走那层壳
description: 选「谁在调、异常怎么处理」，看进入方法时有没有事务、事务名是谁、异常之后表里留几行；依据全部来自本仓库这一轮 spring-tx 5.3.31 + Spring AOP 5.3.31 的实测，下面六道点一下就对答案。
---

<p>同一个方法体、同一个 <code>@Transactional</code>，结局能差出「留两行」和「一行不留再加一个异常」。把「谁在调、异常怎么处理」挑出来，四列结论直接给你。</p>

<style>
  .lab { border: 1px solid #e5e5e5; background: #f8f6f1; padding: 1rem 1.1rem; margin: 1.2rem 0 1.6rem; }
  .lab .row { display: flex; gap: 1.2rem; flex-wrap: wrap; align-items: flex-end; margin-bottom: .8rem; }
  .lab label { font-size: .85rem; color: #555; display: block; margin-bottom: .25rem; }
  .lab select {
    font: inherit; font-size: .85rem; padding: .3rem .5rem; border: 1px solid #d8d5cc;
    background: #fff; font-family: "JetBrains Mono", Consolas, monospace;
  }
  .out { width: 100%; border-collapse: collapse; font-size: .86rem; }
  .out th, .out td { border-bottom: 1px solid #e5e5e5; padding: .38rem .55rem; text-align: left; vertical-align: top; }
  .out thead th { background: #f7f6f2; font-weight: 600; font-size: .8rem; color: #444; white-space: nowrap; }
  .out th:nth-child(1), .out td:nth-child(1) { width: 10rem; }
  .out td.mono { font-family: "JetBrains Mono", Consolas, monospace; }
  .out td.yes { color: #1d6f42; font-weight: 600; }
  .out td.no  { color: #b3261e; font-weight: 600; }
  .sum { font-size: .88rem; margin: .9rem 0 .2rem; line-height: 1.9; }
  .sum b { font-family: "JetBrains Mono", Consolas, monospace; }
  .sum code { font-family: "JetBrains Mono", Consolas, monospace; background: #f2efe8; padding: 0 .25rem; }

  .quiz { margin-top: 2.6rem; }
  .quiz .bar-q { display: flex; align-items: baseline; gap: 1rem; font-size: .85rem; color: #555; margin-bottom: 1rem; }
  .quiz .bar-q button { font: inherit; font-size: .8rem; padding: .2rem .6rem; border: 1px solid #d8d5cc; background: #fff; cursor: pointer; }
  .quiz .q { border-top: 1px solid #e5e5e5; padding: 1rem 0 .4rem; }
  .quiz .q h3 { font-size: .98rem; margin: 0 0 .7rem; line-height: 1.6; }
  .quiz .q h3 .no { color: #b3261e; margin-right: .35rem; }
  .quiz .opt { display: block; width: 100%; text-align: left; font: inherit; font-size: .9rem; line-height: 1.6; padding: .45rem .7rem; margin: .35rem 0; border: 1px solid #e0ddd5; background: #fff; cursor: pointer; border-radius: 3px; }
  .quiz .opt:hover:not(:disabled) { border-color: #b3261e; }
  .quiz .opt:disabled { cursor: default; }
  .quiz .opt .key { display: inline-block; width: 1.3rem; color: #999; }
  .quiz .opt.ok { border-color: #1d6f42; background: #f2f8f2; }
  .quiz .opt.ok .key { color: #1d6f42; font-weight: 700; }
  .quiz .opt.bad { border-color: #b3261e; background: #fdf3f2; }
  .quiz .opt.bad .key { color: #b3261e; font-weight: 700; }
  .quiz .why { display: none; font-size: .86rem; color: #444; background: #faf8f3; border-left: 3px solid #d8d5cc; padding: .5rem .7rem; margin: .3rem 0 .8rem; }
  .quiz .why.show { display: block; }
  .quiz .why b { color: #1a1a1a; }
</style>

<div class="lab">
  <div class="row">
    <div>
      <label>这次调用：谁在调 × 注解写在哪 × 异常怎么处理</label>
      <select id="comb">
        <option value="self" selected>this.inner()　外层 catch 住　RuntimeException</option>
        <option value="proxy">从容器拿代理再调 inner()　外层 catch 住　RuntimeException</option>
        <option value="checked">public 方法直接抛　受检 Exception　默认配置</option>
        <option value="rollback">public 方法直接抛　受检 Exception　rollbackFor = Exception</option>
        <option value="prot">protected 方法抛　RuntimeException　从同包调用</option>
      </select>
    </div>
  </div>

  <table class="out">
    <thead>
      <tr><th>看什么</th><th>结果</th><th>依据</th></tr>
    </thead>
    <tbody id="simBody"></tbody>
  </table>
  <p class="sum" id="sumLine"></p>
</div>

<script>
(function () {
  // 读数全部来自 code/proxy-tx：JDK 1.8.0_171 + spring-tx 5.3.31 + H2 1.4.200
  var S = {
    self: {
      name: "this.inner() · 外层 catch · RuntimeException",
      active: "outer 进来时 true，inner 里也是 true",
      txName: "两层都是 outerCatchesSelf",
      after: "内层异常被外层接住，外层正常返回并提交",
      rows: "2 行",
      rowsOk: false,
      note: "内层那个 @Transactional 没人读：txName 一直是外层方法名，说明它没开新事务，也说明它没生效"
    },
    proxy: {
      name: "代理调 inner() · 外层 catch · RuntimeException",
      active: "outer 进来时 true，inner 里也是 true",
      txName: "两层都是 outerCatchesProxy",
      after: "外层正常返回，提交时抛 UnexpectedRollbackException",
      rows: "0 行",
      rowsOk: true,
      note: "这一轮内层是从代理进去的，失败把整个事务标成 rollback-only，提交阶段被拒"
    },
    checked: {
      name: "public 方法抛受检异常 · 默认配置",
      active: "true",
      txName: "plainChecked",
      after: "异常照抛，出方法时判定「这个异常要回滚吗」→ 否 → 提交",
      rows: "1 行",
      rowsOk: false,
      note: "默认只在 RuntimeException 与 Error 上回滚，受检 Exception 不在里面"
    },
    rollback: {
      name: "public 方法抛受检异常 · rollbackFor = Exception",
      active: "true",
      txName: "rollbackChecked",
      after: "异常照抛，出方法时判定 → 是 → 回滚",
      rows: "0 行",
      rowsOk: true,
      note: "0 行和 1 行的差别全在 rollbackFor 这一项上，事务两轮都开了"
    },
    prot: {
      name: "protected 方法 · RuntimeException · 同包调用",
      active: "false",
      txName: "null",
      after: "异常直接抛出去，没有谁回滚",
      rows: "1 行",
      rowsOk: false,
      note: "Bean 本身是 CGLIB 代理，但壳对这个方法不做事：不生效、不报错、行数照留"
    }
  };

  function build(key) {
    var s = S[key];
    var good = '#1d6f42', bad = '#b3261e';
    var rows = [];
    rows.push(['进入方法时 txActive', s.active, s.active.indexOf('false') === 0 ? bad : good, 'TransactionSynchronizationManager.isActualTransactionActive()']);
    rows.push(['事务名', s.txName, s.txName === 'null' ? bad : '', 'getCurrentTransactionName()：它写着谁，就说明这次调用是从谁那儿进来的']);
    rows.push(['异常之后', s.after, '', '看异常类名与消息，别只看有没有报错']);
    rows.push(['表里剩几行', s.rows, s.rowsOk ? good : bad, s.note]);
    return rows;
  }

  function run() {
    var key = document.getElementById('comb').value;
    var rows = build(key);
    var body = document.getElementById('simBody');
    body.innerHTML = '';
    rows.forEach(function (r) {
      var tr = document.createElement('tr');
      tr.innerHTML = '<td>' + r[0] + '</td><td class="' + (r[2] === '#1d6f42' ? 'yes' : (r[2] === '#b3261e' ? 'no' : '')) + '">' + r[1] +
        '</td><td>' + r[3] + '</td>';
      body.appendChild(tr);
    });

    var tail;
    if (key === 'self') {
      tail = '内层注解白写，但结果看着还「成功」：<b>两行都进去了</b>，因为没人把事务标成 rollback-only。';
    } else if (key === 'proxy') {
      tail = '同一段方法体，只有入口换了：<b>提交阶段抛 UnexpectedRollbackException，一行没留</b>，而且这个异常在你的 catch 之外。';
    } else if (key === 'checked') {
      tail = '事务开了也提交了，<b>受检异常默认不算「该回滚」</b>，1 行留着。';
    } else if (key === 'rollback') {
      tail = '加一个 rollbackFor，<b>同样的异常就回滚了</b>，0 行。';
    } else {
      tail = '壳在，但这一层不拦：<b>txActive=false、txName=null</b>，异常抛出去也没人回滚。';
    }
    document.getElementById('sumLine').innerHTML = '<b>' + S[key].name + '</b><br>' + tail;
  }

  document.getElementById('comb').addEventListener('change', run);
  run();
})();
</script>

<h2>六道题，点一下就对答案</h2>

<div class="quiz">
  <div class="bar-q">
    <span id="score">答对 0 / 0（共 6 题）</span>
    <button id="resetQuiz" type="button">全部重来</button>
  </div>
  <div id="quizBody"></div>
</div>

<script>
(function () {
  var questions = [
    {
      q: '一个类里 <code>this.inner()</code> 调自己另一个标了 <code>@Transactional</code> 的方法，与外层已经开了事务、外层 <code>catch</code> 住异常并正常返回。表里最后几行？',
      opts: ['0 行，内层注解生效了', '1 行，只有外层那行', '2 行，内层那行也在', '2 行，并且外层还会抛 UnexpectedRollbackException'],
      answer: 2,
      why: '本机读数：L1 清表后跑完是 <code>2 行</code>。内层 <code>txName</code> 打成 <code>outerCatchesSelf</code>，说明它没开新事务；异常被外层接住后正常提交，两行都在。'
    },
    {
      q: '同样的方法体，只把调用改成 <code>ctx.getBean(你的类).inner()</code>，外层照样 catch 住异常。结果是什么？',
      opts: ['还是 2 行，没差别', '0 行，外层提交时抛 UnexpectedRollbackException', '1 行，内层回滚、外层提交', '直接抛 IllegalStateException，事务根本不提交'],
      answer: 1,
      why: '本机读数：L2 是 <code>org.springframework.transaction.UnexpectedRollbackException</code>，消息 <code>Transaction rolled back because it has been marked as rollback-only</code>，<code>[rows] L2 = 0</code>。'
    },
    {
      q: 'L2 里外层明明打印了「about to return normally」，为什么最后还是失败？',
      opts: ['因为外层方法体里又抛了一次异常', '因为内层失败已把事务标成 rollback-only，提交阶段直接拒绝', '因为 H2 不支持嵌套事务', '因为 catch 住异常本身就会导致回滚'],
      answer: 1,
      why: '异常抛出点在拦截器的提交阶段，不在方法体里：方法体走完了，提交前发现事务被标记过，就换成 UnexpectedRollbackException。这个异常在方法体之外，catch 不到。'
    },
    {
      q: '事务方法里抛一个受检 <code>Exception</code>，注解只写 <code>@Transactional</code>（默认配置）。表里几行？',
      opts: ['0 行，任何异常都回滚', '1 行，默认只对 RuntimeException 和 Error 回滚', '0 行，但会抛 UnexpectedRollbackException', '取决于数据库是否支持 DDL 回滚'],
      answer: 1,
      why: '本机读数：<code>plainChecked</code> 抛 <code>java.lang.Exception</code> 后是 <code>1 行</code>；同一个异常加 <code>rollbackFor = Exception.class</code> 才是 <code>0 行</code>。两轮 <code>txActive</code> 都是 true。'
    },
    {
      q: '把 <code>@Transactional</code> 写在一个 <code>protected</code> 方法上（同一个 Bean 里还有 public 的事务方法），方法体里打 <code>txActive</code>。看到什么？',
      opts: ['true，事务正常开', 'false、txName=null，行数照留', '启动就报错，容器起不来', 'true，但提交时会失败'],
      answer: 1,
      why: '本机读数：<code>protectedTx body, txActive=false txName=null</code>，抛异常后 <code>1 行</code>；同一个 Bean 的 <code>publicTx</code> 是 <code>txActive=true txName=lab.AccessService.publicTx</code>、<code>0 行</code>。'
    },
    {
      q: '在一个 <code>@Transactional</code> 方法里连拿两次 <code>DataSourceUtils.getConnection</code>，方法返回后再拿一次。三者的关系是？',
      opts: ['三次都是同一个连接', '方法内两次相同、autoCommit=false；方法外是另一条连接、autoCommit=true', '方法内两次不同，方法外又相同', '三次都不同，事务靠 SQL 语句自己控制'],
      answer: 1,
      why: '本机读数：<code>in tx, sameConnection=true autoCommit=false</code>；<code>after tx, sameConnection=false autoCommit=true</code>。事务边界就是「同一个连接 + autoCommit 关掉」这一对的存活区间，由拦截器在方法调用前后开关。'
    }
  ];

  var body = document.getElementById('quizBody');
  var scoreEl = document.getElementById('score');
  var answered = 0;
  var correct = 0;
  var keys = ['A', 'B', 'C', 'D'];

  function build() {
    body.innerHTML = '';
    answered = 0;
    correct = 0;
    updateScore();
    questions.forEach(function (item, qi) {
      var wrap = document.createElement('div');
      wrap.className = 'q';

      var h = document.createElement('h3');
      h.innerHTML = '<span class="no">' + (qi + 1) + '.</span>' + item.q;
      wrap.appendChild(h);

      var why = document.createElement('div');
      why.className = 'why';
      why.innerHTML = '<b>答案：</b>' + item.why;

      var done = false;
      item.opts.forEach(function (text, oi) {
        var btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'opt';
        btn.innerHTML = '<span class="key">' + keys[oi] + '</span>' + text;
        btn.addEventListener('click', function () {
          if (done) return;
          done = true;
          answered++;
          var opts = wrap.querySelectorAll('.opt');
          opts.forEach(function (o) { o.disabled = true; });
          opts[item.answer].classList.add('ok');
          if (oi === item.answer) {
            correct++;
          } else {
            btn.classList.add('bad');
          }
          why.classList.add('show');
          updateScore();
        });
        wrap.appendChild(btn);
      });

      wrap.appendChild(why);
      body.appendChild(wrap);
    });
  }

  function updateScore() {
    scoreEl.textContent = '答对 ' + correct + ' / ' + answered + '（共 ' + questions.length + ' 题）';
  }

  document.getElementById('resetQuiz').addEventListener('click', build);
  build();
})();
</script>
