#include "AsyncWorker.h"

namespace utils {

AsyncWorker& AsyncWorker::instance(){ static AsyncWorker w; return w; }

void AsyncWorker::start(size_t n){
    if(running_) return;
    running_=true;
    for(size_t i=0;i<n;++i){
        workers_.emplace_back([this]{
            while(running_){
                std::function<void()> task;
                {
                    std::unique_lock<std::mutex> lk(mtx_);
                    cv_.wait(lk, [this]{ return !q_.empty() || !running_; });
                    if(!running_ && q_.empty()) return;
                    if(q_.empty()) continue;
                    task = std::move(q_.front()); q_.pop();
                }
                try{ task(); }catch(...){}
            }
        });
    }
}
void AsyncWorker::stop(){
    running_=false;
    cv_.notify_all();
    for(auto &t: workers_) if(t.joinable()) t.join();
    workers_.clear();
}
void AsyncWorker::enqueue(std::function<void()> task){
    {
        std::lock_guard<std::mutex> lk(mtx_);
        // cap queue 10K to avoid RAM bloat
        if(q_.size()>10000) return;
        q_.push(std::move(task));
    }
    cv_.notify_one();
}
size_t AsyncWorker::queueSize() const { std::lock_guard<std::mutex> lk(mtx_); return q_.size(); }

} // namespace utils
